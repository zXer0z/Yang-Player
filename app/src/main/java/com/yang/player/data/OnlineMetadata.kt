package com.yang.player.data

import android.content.Context
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.AtomicFile
import androidx.media3.common.util.UnstableApi
import com.yang.player.lyrics.LyricsRepository
import com.yang.player.model.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection 
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext
import kotlin.math.abs

enum class CompletionKind { METADATA, ARTWORK, LYRICS }

data class MetadataMatch(
    val id: String, val title: String, val artist: String, val album: String,
    val durationMs: Long, val artwork: String = "", val lyrics: String = "",
    val synced: Boolean = false, val sourceUrl: String = ""
)

/** Explicit searches only. No audio upload and no changes to the original audio files. */
@UnstableApi
class OnlineMetadata private constructor(private val context: Context) {
    private val prefs = context.getSharedPreferences("metadata_completion_v1", Context.MODE_PRIVATE)
    private val revision = MutableStateFlow(0L)
    val changes = revision.asStateFlow()
    private val writeLock = Mutex()

    private fun sha256(value: String) = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun key(song: Song) = sha256(song.mediaUri)

    private fun pathKey(song: Song): String? = song.dataPath.trim().takeIf { it.isNotBlank() }?.let { "path:${sha256(it)}" }

    private fun readSavedJson(song: Song): String? =
        prefs.getString(key(song), null) ?: pathKey(song)?.let { prefs.getString(it, null) }

    private fun writeSavedJson(song: Song, payload: String): Boolean {
        val editor = prefs.edit().putString(key(song), payload)
        pathKey(song)?.let { editor.putString(it, payload) }
        return editor.commit()
    }

    private fun storeArtwork(song: Song, bytes: ByteArray): File {
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) }.take(16)
        val file = File(context.filesDir, "completed_artwork/${key(song)}-$hash.jpg")
        file.parentFile?.mkdirs()
        writeAtomic(file, bytes)
        return file
    }

    private fun deleteSavedArtwork(song: Song) {
        val saved = JSONObject(readSavedJson(song) ?: "{}").optString("artwork")
        if (saved.isBlank()) return
        val file = File(saved)
        if (file.canonicalFile.parentFile == File(context.filesDir, "completed_artwork").canonicalFile) file.delete()
    }

    private fun savedRecord(song: Song): JSONObject {
        val saved = JSONObject(readSavedJson(song) ?: "{}")
        if (!saved.has("original")) {
            val id = Uri.parse(song.mediaUri).lastPathSegment.orEmpty()
            val art = if (song.isOnline && song.artworkUri?.startsWith("file:") == true && id.matches(Regex("[A-Za-z0-9_-]{11}")))
                "https://i.ytimg.com/vi/$id/hqdefault.jpg" else song.artworkUri.orEmpty()
            saved.put("original", JSONObject().put("title", song.title).put("artist", song.artist)
                .put("album", song.album).put("artwork", art))
        }
        return saved
    }

    fun apply(song: Song): Song {
        val raw = readSavedJson(song) ?: return song
        val saved = runCatching { JSONObject(raw) }.getOrDefault(JSONObject())
        val original = saved.optJSONObject("original")
        val customTitle = saved.optString("title").takeIf { it.isNotBlank() } ?: original?.optString("title") ?: song.title
        val customArtist = saved.optString("artist").takeIf { it.isNotBlank() } ?: original?.optString("artist") ?: song.artist
        val customAlbum = saved.optString("album").takeIf { it.isNotBlank() } ?: original?.optString("album") ?: song.album
        val cover = saved.optString("artwork").takeIf { it.isNotBlank() && File(it).isFile }
        return song.copy(
            title = customTitle,
            artist = customArtist,
            album = customAlbum,
            artworkUri = cover?.let { Uri.fromFile(File(it)).toString() } ?: original?.optString("artwork")?.takeIf(String::isNotBlank) ?: song.artworkUri
        )
    }

    /** Conservative automatic lookup for original YouTube recordings only. */
    suspend fun prepareYouTube(song: Song): Song = withContext(Dispatchers.IO) {
        if (!song.isOnline) return@withContext song
        if (savedRecord(song).optBoolean("manual")) return@withContext apply(song)
        val identity = YouTubeIdentity.original(song.title, song.artist) ?: return@withContext song
        val attemptKey = "youtube_lookup:" + key(song)
        if (System.currentTimeMillis() - prefs.getLong(attemptKey, 0) < 24 * 60 * 60 * 1000L) return@withContext apply(song)
        var failed = false
        suspend fun lookup(kind: CompletionKind, toleranceMs: Long): MetadataMatch? {
            return try {
                search("${identity.first} ${identity.second}", kind, song).firstOrNull {
                    YouTubeIdentity.key(it.title) == YouTubeIdentity.key(identity.first) &&
                        YouTubeIdentity.key(it.artist) == YouTubeIdentity.key(identity.second) &&
                        song.durationMs > 0 && it.durationMs > 0 && abs(song.durationMs - it.durationMs) <= toleranceMs
                }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { failed = true; null }
        }
        if (apply(song).artworkUri == song.artworkUri) {
            lookup(CompletionKind.ARTWORK, 10_000L)?.let { match ->
                try {
                    val bytes = fetch(match.artwork, 8 * 1024 * 1024, artwork = true)
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    require(bounds.outWidth in 1..4096 && bounds.outHeight in 1..4096)
                    writeLock.withLock {
                        val saved = savedRecord(song)
                        if (saved.optBoolean("manual")) return@withLock
                        val file = storeArtwork(song, bytes)
                        saved.put("artwork", file.absolutePath)
                        check(writeSavedJson(song, saved.toString()))
                        revision.value++
                    }
                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { failed = true }
            }
        }
        val lyrics = LyricsRepository(context)
        if (!savedRecord(song).optBoolean("manualLyrics") && lyrics.load(song) == null) {
            lookup(CompletionKind.LYRICS, 3_000L)?.let { match ->
                try {
                    writeLock.withLock {
                        val saved = savedRecord(song)
                        if (!saved.optBoolean("manual") && !saved.optBoolean("manualLyrics") && lyrics.load(song) == null) {
                            lyrics.saveOnline(song, match.lyrics)
                            revision.value++
                        }
                    }
                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { failed = true }
            }
        }
        if (!failed) prefs.edit().putLong(attemptKey, System.currentTimeMillis()).apply()
        apply(song)
    }

    fun hasCustomArtwork(song: Song): Boolean {
        val raw = readSavedJson(song) ?: return false
        val saved = runCatching { JSONObject(raw) }.getOrDefault(JSONObject())
        val cover = saved.optString("artwork")
        return cover.isNotBlank() && File(cover).isFile
    }

    fun hasCustomChanges(song: Song): Boolean {
        val raw = readSavedJson(song) ?: return false
        return runCatching { val row = JSONObject(raw); listOf("title", "artist", "album", "artwork").any(row::has) }.getOrDefault(false)
    }

    suspend fun hasArtwork(song: Song): Boolean = withContext(Dispatchers.IO) {
        val current = apply(song)
        if (current.artworkUri != null && current.artworkUri != song.mediaUri) {
            val uri = Uri.parse(current.artworkUri)
            if (uri.scheme in setOf("http", "https")) return@withContext true
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            runCatching { context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) } }
            if (bounds.outWidth > 0 && bounds.outHeight > 0) return@withContext true
        }
        val reader = MediaMetadataRetriever()
        try {
            reader.setDataSource(context, Uri.parse(song.mediaUri))
            reader.embeddedPicture?.isNotEmpty() == true
        } catch (_: Exception) {
            false
        } finally { runCatching { reader.release() } }
    }

    suspend fun search(query: String, kind: CompletionKind, song: Song): List<MetadataMatch> = withContext(Dispatchers.IO) {
        require(query.trim().length >= 2) { "Escribe al menos dos caracteres." }
        val term = URLEncoder.encode(query.trim().take(240), "UTF-8")
        val rows = if (kind == CompletionKind.LYRICS) JSONArray(String(fetch("https://lrclib.net/api/search?q=$term", 4 * 1024 * 1024), Charsets.UTF_8))
        else JSONObject(String(fetch("https://itunes.apple.com/search?media=music&entity=song&country=us&limit=25&term=$term", 2 * 1024 * 1024), Charsets.UTF_8)).getJSONArray("results")
        (0 until minOf(rows.length(), 100)).mapNotNull { index ->
            val row = rows.getJSONObject(index)
            if (kind == CompletionKind.LYRICS) {
                val synced = row.optString("syncedLyrics").takeUnless { it == "null" }.orEmpty()
                val plain = row.optString("plainLyrics").takeUnless { it == "null" }.orEmpty()
                if (synced.isBlank() && plain.isBlank()) null else MetadataMatch(
                    row.optString("id"), row.optString("trackName"), row.optString("artistName"), row.optString("albumName"),
                    (row.optDouble("duration", 0.0) * 1000).toLong(), lyrics = synced.ifBlank { plain },
                    synced = synced.isNotBlank(), sourceUrl = "https://lrclib.net/")
            } else {
                val art = row.optString("artworkUrl100").replace("http://", "https://")
                    .replace("100x100bb", "600x600bb")
                if (row.optString("kind") != "song" || (kind == CompletionKind.ARTWORK && art.isBlank())) null
                else MetadataMatch(row.optString("trackId"), row.optString("trackName"), row.optString("artistName"),
                    row.optString("collectionName"), row.optLong("trackTimeMillis"), art,
                    sourceUrl = "https://music.apple.com/us/song/" + row.optLong("trackId"))
            }
        }.distinctBy { it.id }.sortedBy { if (song.durationMs > 0 && it.durationMs > 0) abs(song.durationMs - it.durationMs) else Long.MAX_VALUE }
    }

    suspend fun saveCustomTags(
        song: Song,
        title: String,
        artist: String,
        album: String,
        artworkUriOrUrl: String? = null,
        removeArtwork: Boolean = false
    ): String = writeLock.withLock {
        withContext(Dispatchers.IO) {
            val k = key(song)
            val saved = savedRecord(song).put("manual", true)
            if (title.isNotBlank()) saved.put("title", title.trim())
            if (artist.isNotBlank()) saved.put("artist", artist.trim())
            if (album.isNotBlank()) saved.put("album", album.trim())

            if (removeArtwork) {
                deleteSavedArtwork(song)
                saved.remove("artwork")
            } else if (!artworkUriOrUrl.isNullOrBlank()) {
                val existingArtwork = saved.optString("artwork")
                val isSameLocal = existingArtwork.isNotBlank() && (artworkUriOrUrl == existingArtwork || artworkUriOrUrl == Uri.fromFile(File(existingArtwork)).toString())
                if (!isSameLocal) {
                    val bytes: ByteArray = if (artworkUriOrUrl.startsWith("http://") || artworkUriOrUrl.startsWith("https://")) {
                        fetch(artworkUriOrUrl, 8 * 1024 * 1024, artwork = true)
                    } else {
                        val parsed = Uri.parse(artworkUriOrUrl)
                        context.contentResolver.openInputStream(parsed)?.use { it.readBytes() }
                            ?: error("No se pudo leer la imagen seleccionada.")
                    }
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    require(bounds.outWidth in 1..4096 && bounds.outHeight in 1..4096) { "La imagen no es válida." }
                    val file = storeArtwork(song, bytes)
                    saved.put("artwork", file.absolutePath)
                }
            }

            require(writeSavedJson(song, saved.toString())) { "No se pudieron guardar los datos." }
            revision.value++
            "Cambios guardados en Yang."
        }
    }

    suspend fun resetToOriginal(song: Song): String = writeLock.withLock {
        withContext(Dispatchers.IO) {
            val k = key(song)
            deleteSavedArtwork(song)
            val saved = savedRecord(song).put("manual", true)
            listOf("title", "artist", "album", "artwork").forEach(saved::remove)
            check(writeSavedJson(song, saved.toString()))
            revision.value++
            "Etiquetas restablecidas a las originales."
        }
    }

    suspend fun saveLyrics(song: Song, text: String): String = writeLock.withLock {
        withContext(Dispatchers.IO) {
            LyricsRepository(context).saveOnline(song, text)
            revision.value++
            "Letra guardada en Yang."
        }
    }

    suspend fun removeLyrics(song: Song): String = writeLock.withLock {
        withContext(Dispatchers.IO) {
            LyricsRepository(context).removeLyrics(song)
            check(writeSavedJson(song, savedRecord(song).put("manualLyrics", true).toString()))
            revision.value++
            "Letra eliminada."
        }
    }

    suspend fun save(song: Song, match: MetadataMatch, kind: CompletionKind): String = writeLock.withLock {
        withContext(Dispatchers.IO) {
            val k = key(song)
            val saved = savedRecord(song).put("manual", true)
            val message = when (kind) {
                CompletionKind.METADATA -> {
                    if (match.title.isNotBlank()) saved.put("title", match.title.trim())
                    if (match.artist.isNotBlank()) saved.put("artist", match.artist.trim())
                    if (match.album.isNotBlank()) saved.put("album", match.album.trim())
                    "Datos actualizados en Yang."
                }
                CompletionKind.ARTWORK -> {
                    require(match.artwork.isNotBlank()) { "Este resultado no tiene carátula." }
                    val bytes = fetch(match.artwork, 8 * 1024 * 1024, artwork = true)
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    require(bounds.outWidth in 1..4096 && bounds.outHeight in 1..4096) { "La imagen recibida no es válida." }
                    val file = storeArtwork(song, bytes)
                    saved.put("artwork", file.absolutePath)
                    "Carátula guardada en Yang."
                }
                CompletionKind.LYRICS -> {
                    val repository = LyricsRepository(context)
                    repository.saveOnline(song, match.lyrics)
                    "Letra guardada en Yang."
                }
            }
            require(writeSavedJson(song, saved.toString())) { "No se pudieron guardar los datos." }
            revision.value++
            message
        }
    }

    private suspend fun fetch(address: String, maxBytes: Int, artwork: Boolean = false): ByteArray {
        var url = URL(address)
        repeat(5) {
            val host = url.host.lowercase()
            val allowedArtworkHost = host == "mzstatic.com" || host.endsWith(".mzstatic.com") ||
                host == "ytimg.com" || host.endsWith(".ytimg.com") ||
                host == "ggpht.com" || host.endsWith(".ggpht.com") ||
                host == "googleusercontent.com" || host.endsWith(".googleusercontent.com")
            require(url.protocol == "https" && url.userInfo == null &&
                if (artwork) allowedArtworkHost
                else host in setOf("itunes.apple.com", "lrclib.net")) { "La fuente devolvió una dirección no válida." }
            coroutineContext.ensureActive()
            val connection = url.openConnection() as HttpURLConnection
            connection.connectTimeout = 12_000
            connection.readTimeout = 15_000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("User-Agent", "YangPlayer/1.0 (metadata lookup)")
            connection.setRequestProperty("Accept", if (artwork) "image/*" else "application/json")
            try {
                val status = connection.responseCode
                if (status in 300..399) {
                    url = URL(url, connection.getHeaderField("Location") ?: error("Redirección incompleta."))
                } else {
                    require(status == 200) { if (status == 429) "Demasiadas búsquedas. Espera un momento." else "La fuente no está disponible (HTTP $status)." }
                    require(connection.contentLengthLong <= maxBytes) { "La respuesta es demasiado grande." }
                    return connection.inputStream.use { input ->
                        val output = ByteArrayOutputStream()
                        val buffer = ByteArray(8192)
                        while (true) {
                            coroutineContext.ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            require(output.size() + count <= maxBytes) { "La respuesta es demasiado grande." }
                            output.write(buffer, 0, count)
                        }
                        output.toByteArray()
                    }
                }
            } finally { connection.disconnect() }
        }
        error("La fuente redirigió demasiadas veces.")
    }

    companion object {
        @Volatile private var instance: OnlineMetadata? = null
        fun get(context: Context): OnlineMetadata = instance ?: synchronized(this) {
            instance ?: OnlineMetadata(context.applicationContext).also { instance = it }
        }
        fun missing(value: String) = value.trim().lowercase() in setOf("", "<unknown>", "unknown", "unknown artist", "unknown album", "desconocido", "artista desconocido", "álbum desconocido", "album desconocido", "sin título", "sin titulo")
        fun writeAtomic(file: File, bytes: ByteArray) {
            val atomic = AtomicFile(file)
            val output = atomic.startWrite()
            try { output.write(bytes); atomic.finishWrite(output) }
            catch (error: Exception) { atomic.failWrite(output); throw error }
        }
    }
}
