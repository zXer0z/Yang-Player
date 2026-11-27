package com.yang.player.online

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.DocumentsContract
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import com.yang.player.data.CompletionKind
import com.yang.player.data.DocumentAudioLibrary
import com.yang.player.data.MetadataMatch
import com.yang.player.data.OnlineMetadata
import com.yang.player.model.Song
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

internal data class YouTubeDownloadStatus(
    val title: String,
    val stage: String,
    val running: Boolean,
    val progress: Int? = null
)

internal data class DownloadedMedia(val uri: Uri, val title: String, val mimeType: String)

@UnstableApi
internal class YouTubeDownloads private constructor(private val context: Context) {
    private val prefs = context.getSharedPreferences("youtube_downloads", Context.MODE_PRIVATE)
    private val resolver = context.contentResolver
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _status = MutableStateFlow<YouTubeDownloadStatus?>(null)
    val status = _status.asStateFlow()
    private val _audioDocuments = MutableStateFlow(prefs.getStringSet("audio_files", emptySet()).orEmpty().toSet())
    val audioDocuments = _audioDocuments.asStateFlow()
    private val _history = MutableStateFlow(readHistory())
    val history = _history.asStateFlow()
    private data class Request(val song: Song, val optionId: String, val folder: Uri, val complete: Boolean)
    private var pending: Request? = null
    private var job: Job? = null
    private var lastProgressAt = 0L

    fun folder(): Uri? = prefs.getString("folder", null)?.let(Uri::parse)?.takeIf { uri ->
        resolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission && it.isWritePermission }
    }

    private fun readHistory(): List<DownloadedMedia> {
        val rows = runCatching { JSONArray(prefs.getString("history", "[]")) }.getOrDefault(JSONArray())
        val recorded = (0 until rows.length()).mapNotNull {
            val row = rows.optJSONObject(it) ?: return@mapNotNull null
            val uri = Uri.parse(row.optString("uri"))
            if (uri.scheme != "content") null else DownloadedMedia(uri, row.optString("title"), row.optString("mime"))
        }
        val legacy = audioDocuments.value.mapNotNull { value ->
            val uri = Uri.parse(value)
            if (uri.scheme == "content") {
                val name = runCatching { DocumentsContract.getDocumentId(uri).substringAfterLast('/').substringAfterLast(':') }.getOrNull()
                DownloadedMedia(uri, name ?: "Audio descargado", "audio/*")
            } else null
        }
        return (recorded + legacy).distinctBy { it.uri }
    }

    private fun writeHistory(updated: List<DownloadedMedia>) {
        val entries = JSONArray()
        updated.forEach { entries.put(JSONObject().put("uri", it.uri.toString()).put("title", it.title).put("mime", it.mimeType)) }
        prefs.edit().putString("history", entries.toString()).apply()
        _history.value = updated
    }

    @Synchronized
    private fun record(item: DownloadedMedia) {
        writeHistory((listOf(item) + _history.value).distinctBy { it.uri })
        if (item.mimeType.startsWith("audio/")) {
            val files = audioDocuments.value + item.uri.toString()
            prefs.edit().putStringSet("audio_files", files).apply()
            _audioDocuments.value = files
        }
    }

    suspend fun openDownloadedAudio(item: DownloadedMedia): Song = withContext(Dispatchers.IO) {
        OnlineMetadata.get(context).apply(DocumentAudioLibrary(context).openDownload(item.uri))
    }

    @Synchronized
    fun refreshDownloadTitle(uri: Uri, title: String) {
        if (title.isNotBlank()) writeHistory(_history.value.map { if (it.uri == uri) it.copy(title = title) else it })
    }

    suspend fun delete(item: DownloadedMedia): Song? = withContext(Dispatchers.IO) {
        val song = if (item.mimeType.startsWith("audio/")) optional { openDownloadedAudio(item) } else null
        if (!DocumentsContract.deleteDocument(resolver, item.uri)) throw IOException("El proveedor no pudo eliminar el archivo.")
        synchronized(this@YouTubeDownloads) {
            writeHistory(_history.value.filterNot { it.uri == item.uri })
            val files = audioDocuments.value - item.uri.toString()
            prefs.edit().putStringSet("audio_files", files).apply()
            _audioDocuments.value = files
        }
        song
    }

    fun chooseFolder(uri: Uri) {
        resolver.takePersistableUriPermission(
            uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        )
        prefs.edit().putString("folder", uri.toString()).apply()
    }

    fun cancel() {
        val waiting = pending
        if (waiting == null) {
            job?.cancel()
        } else {
            pending = null
            update(waiting.song, "Descarga cancelada", running = false)
        }
    }

    fun start(song: Song, optionId: String, folder: Uri, complete: Boolean) {
        if (_status.value?.running == true) return
        pending = Request(song, optionId, folder, complete)
        _status.value = YouTubeDownloadStatus(song.title, "Preparando descarga…", running = true)
        try {
            ContextCompat.startForegroundService(context, Intent(context, YouTubeDownloadService::class.java))
        } catch (_: Exception) {
            pending = null
            update(song, "No se pudo iniciar la descarga", running = false)
        }
    }

    fun runPending(onFinished: () -> Unit): Boolean {
        val request = pending ?: return false
        pending = null
        job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val song = request.song
            try {
                val completed = withContext(Dispatchers.IO) { save(song, request.optionId, request.folder, request.complete) }
                update(song, completed, running = false)
            } catch (_: CancellationException) {
                val alreadySaved = _status.value?.stage == "Completando metadatos y letras…"
                update(song, if (alreadySaved) "Descarga lista · autocompletado cancelado" else "Descarga cancelada", running = false)
            } catch (_: Exception) {
                update(song, "No se pudo guardar la descarga", running = false)
            } finally {
                onFinished()
            }
        }
        return true
    }

    suspend fun downloadedSongs(): List<Song> {
        val library = DocumentAudioLibrary(context)
        return audioDocuments.value.mapNotNull { value ->
            currentCoroutineContext().ensureActive()
            try {
                library.openDownload(Uri.parse(value))
            } catch (_: Exception) {
                null
            }
        }
    }

    private suspend fun save(song: Song, optionId: String, folder: Uri, complete: Boolean): String {
        val parent = DocumentsContract.buildDocumentUriUsingTree(folder, DocumentsContract.getTreeDocumentId(folder))
        val work = mutableListOf<File>()
        fun temp(): File = File.createTempFile("yt-download-", ".tmp", context.cacheDir).also(work::add)
        var document: Uri? = null
        var saved = false
        try {
            val main = temp()
            val companion = temp()
            var option = loadOption(song, optionId)
            try {
                fetchMedia(song, option, main, companion)
            } catch (error: HttpDataSource.InvalidResponseCodeException) {
                if (error.responseCode !in setOf(403, 410)) throw error
                option = loadOption(song, optionId, refresh = true)
                fetchMedia(song, option, main, companion)
            }
            val media = if (option.audioUri != null) {
                update(song, "Uniendo video y audio…")
                temp().also { merge(main, companion, it, option.muxFormat) }
            } else main
            val baseName = safeName(listOf(song.title, song.artist).filter(String::isNotBlank).joinToString(" - "))
            val quality = if (option.kind == DownloadKind.VIDEO) " (${option.quality}p)" else ""
            val filename = "$baseName$quality.${option.extension}"
            update(song, "Guardando archivo…")
            document = DocumentsContract.createDocument(resolver, parent, option.mimeType, filename)
                ?: throw IOException("No se pudo crear el archivo de destino.")
            resolver.openOutputStream(document, "w")?.use { output ->
                media.inputStream().use { input ->
                    val buffer = ByteArray(128 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                    }
                }
            } ?: throw IOException("No se pudo escribir en la carpeta.")
            saved = true
            var item = DownloadedMedia(document, song.title, option.mimeType)
            if (option.kind == DownloadKind.AUDIO) {
                try {
                    if (complete) {
                        update(song, "Completando metadatos y letras…")
                        val result = optional { completeMetadata(song, document) }
                        if (result != null && result.displayTitle.isNotBlank()) {
                            item = item.copy(title = result.displayTitle)
                        }
                        return when {
                            result?.catalogMatched == true -> "Descarga lista · datos guardados en Yang"
                            result?.basicSaved == true -> "Descarga lista · datos básicos de YouTube guardados"
                            else -> "Descarga lista · sin coincidencias de metadatos"
                        }
                    }
                } finally {
                    record(item)
                }
            } else record(item)
            return "Descarga lista"
        } finally {
            if (!saved) document?.let { runCatching { DocumentsContract.deleteDocument(resolver, it) } }
            work.forEach(File::delete)
        }
    }

    private suspend fun loadOption(song: Song, id: String, refresh: Boolean = false): YouTubeDownloadOption =
        YouTubeDownloadOptions.load(song.mediaUri, refresh).firstOrNull { it.id == id }
            ?: throw IOException("Esta calidad dejó de estar disponible.")

    private suspend fun fetchMedia(song: Song, option: YouTubeDownloadOption, main: File, companion: File) {
        val stage = if (option.kind == DownloadKind.AUDIO) "Descargando canción…" else "Descargando video…"
        lastProgressAt = 0
        if (option.kind == DownloadKind.AUDIO) downloadAudio(option.uri, main) { updateProgress(song, stage, it) }
        else download(option.uri, main) { updateProgress(song, stage, it) }
        option.audioUri?.let { uri ->
            lastProgressAt = 0
            downloadAudio(uri, companion) { updateProgress(song, "Descargando audio del video…", it) }
        }
    }

    private suspend fun downloadAudio(uri: Uri, destination: File, progress: (Int?) -> Unit) {
        progress(null)
        try {
            if (downloadAudioRanges(uri, destination, progress)) return
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IOException) {
            // Some CDN responses do not support independent ranges.
        }
        lastProgressAt = 0L
        download(uri, destination, progress)
    }

    private suspend fun download(uri: Uri, destination: File, onProgress: (Int?) -> Unit) {
        val source = DefaultHttpDataSource.Factory().setUserAgent(OnlineAudio.UA)
            .setConnectTimeoutMs(12_000).setReadTimeoutMs(15_000).createDataSource()
        try {
            onProgress(null)
            val expected = source.open(DataSpec(uri))
            if (source.uri?.let(YouTubeDownloadOptions::isYouTubeMediaUri) != true) throw IOException("Origen no válido.")
            destination.outputStream().buffered().use { output ->
                val buffer = ByteArray(128 * 1024)
                var total = 0L
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = source.read(buffer, 0, buffer.size)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                    total += count
                    onProgress(if (expected > 0) (total * 100 / expected).toInt().coerceIn(0, 100) else null)
                }
                if (total == 0L || (expected > 0 && total != expected)) throw IOException("Descarga incompleta.")
            }
        } finally {
            source.close()
        }
    }

    private suspend fun merge(video: File, audio: File, output: File, format: Int) {
        val picture = MediaExtractor()
        val sound = MediaExtractor()
        try {
            picture.setDataSource(video.absolutePath)
            sound.setDataSource(audio.absolutePath)
            val videoFormat = selectTrack(picture, "video/")
            val audioFormat = selectTrack(sound, "audio/")
            val muxer = MediaMuxer(output.absolutePath, format)
            try {
                val videoIndex = muxer.addTrack(videoFormat)
                val audioIndex = muxer.addTrack(audioFormat)
                if (format == MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4 &&
                    videoFormat.containsKey(MediaFormat.KEY_ROTATION)
                ) {
                    muxer.setOrientationHint(videoFormat.getInteger(MediaFormat.KEY_ROTATION))
                }
                muxer.start()
                var buffer = ByteBuffer.allocateDirect(4 * 1024 * 1024)
                val info = MediaCodec.BufferInfo()
                while (picture.sampleTime >= 0 || sound.sampleTime >= 0) {
                    currentCoroutineContext().ensureActive()
                    val useVideo = picture.sampleTime >= 0 && (sound.sampleTime < 0 || picture.sampleTime <= sound.sampleTime)
                    val extractor = if (useVideo) picture else sound
                    buffer.clear()
                    if (Build.VERSION.SDK_INT >= 28 && extractor.sampleSize > buffer.capacity()) {
                        val size = extractor.sampleSize
                        require(size <= 32L * 1024 * 1024) { "Cuadro de video demasiado grande." }
                        buffer = ByteBuffer.allocateDirect(size.toInt())
                    }
                    val size = extractor.readSampleData(buffer, 0)
                    if (size <= 0 || size > buffer.capacity()) throw IOException("Muestra multimedia incompleta.")
                    val flags = if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) {
                        MediaCodec.BUFFER_FLAG_KEY_FRAME
                    } else 0
                    info.set(0, size, extractor.sampleTime, flags)
                    muxer.writeSampleData(if (useVideo) videoIndex else audioIndex, buffer, info)
                    extractor.advance()
                }
                muxer.stop()
            } finally {
                muxer.release()
            }
        } finally {
            picture.release()
            sound.release()
        }
    }

    private fun selectTrack(extractor: MediaExtractor, type: String): MediaFormat {
        for (index in 0 until extractor.trackCount) {
            val format = extractor.getTrackFormat(index)
            if (format.getString(MediaFormat.KEY_MIME)?.startsWith(type) == true) {
                extractor.selectTrack(index)
                return format
            }
        }
        throw IOException("Falta una pista para completar el video.")
    }

    private data class CompletionOutcome(
        val catalogMatched: Boolean,
        val basicSaved: Boolean,
        val displayTitle: String
    )

    private suspend fun completeMetadata(source: Song, document: Uri): CompletionOutcome = coroutineScope {
        val catalog = OnlineMetadata.get(context)
        val local = DocumentAudioLibrary(context).openDownload(document)
        val identity = source.copy(durationMs = local.durationMs)
        val queries = buildDownloadMetadataQueries(identity)

        var tags: MetadataMatch? = null
        for (query in queries) {
            val candidates = optional { catalog.search(query, CompletionKind.METADATA, identity) }.orEmpty()
            tags = pickBestDownloadedMatch(identity, candidates)
            if (tags != null) break
        }

        val lyricQueries = buildList {
            if (tags != null) add("${tags.title} ${tags.artist}".trim())
            addAll(queries)
        }.distinct()
        var lyric: MetadataMatch? = null
        for (query in lyricQueries) {
            val candidates = optional { catalog.search(query, CompletionKind.LYRICS, identity) }.orEmpty()
            val targetSong = if (tags != null) identity.copy(title = tags.title, artist = tags.artist) else identity
            lyric = pickBestDownloadedMatch(targetSong, candidates)
            if (lyric != null) break
        }

        val tagsSaved = if (tags != null) {
            val saved = optional {
                catalog.saveCustomTags(
                    song = local,
                    title = tags.title,
                    artist = tags.artist,
                    album = tags.album,
                    artworkUriOrUrl = tags.artwork.takeIf { it.isNotBlank() }
                )
            } != null
            saved
        } else false

        val lyricsSaved = lyric?.let { optional { catalog.saveLyrics(local, it.lyrics) } != null } == true

        if (tagsSaved || lyricsSaved) {
            return@coroutineScope CompletionOutcome(
                catalogMatched = true,
                basicSaved = false,
                displayTitle = tags?.title?.takeIf { it.isNotBlank() } ?: cleanDownloadTitle(source.title)
            )
        }

        // Fallback: save cleaned YouTube title, artist, and thumbnail so the track still looks clean in Yang.
        val parsed = parseDownloadTrackInfo(source.title, source.artist)
        val fallbackTitle = parsed.title.ifBlank { cleanDownloadTitle(source.title) }
        val fallbackArtist = parsed.artist.ifBlank { cleanDownloadArtist(source.artist) }
        val fallbackArt = source.artworkUri?.takeIf { it.startsWith("https://") }
        val basicSaved = optional {
            catalog.saveCustomTags(
                song = local,
                title = fallbackTitle,
                artist = fallbackArtist,
                album = "",
                artworkUriOrUrl = fallbackArt
            )
        } != null
        CompletionOutcome(
            catalogMatched = false,
            basicSaved = basicSaved,
            displayTitle = fallbackTitle
        )
    }

    private suspend fun <T> optional(block: suspend () -> T): T? = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    private fun safeName(value: String): String = value.map { character ->
        if (character.isISOControl() || character in "<>:\"/\\|?*") '_' else character
    }.joinToString("").trim(' ', '.').take(100).ifBlank { "Descarga de Yang" }

    @Synchronized
    private fun updateProgress(song: Song, stage: String, progress: Int?) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastProgressAt < 750 && progress != 100) return
        lastProgressAt = now
        update(song, stage, progress = progress)
    }

    private fun update(song: Song, stage: String, running: Boolean = true, progress: Int? = null) {
        _status.value = YouTubeDownloadStatus(song.title, stage, running, progress)
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) return
        runCatching { NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification()) }
    }

    fun notification(): Notification {
        val current = status.value
        context.getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Descargas de Yang", NotificationManager.IMPORTANCE_LOW))
        return NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(if (current?.running == true) android.R.drawable.stat_sys_download else android.R.drawable.stat_sys_download_done)
            .setContentTitle(current?.title ?: "Descargas de Yang")
            .setContentText(current?.stage)
            .setOnlyAlertOnce(true)
            .setOngoing(current?.running == true)
            .setAutoCancel(current?.running != true)
            .apply { if (current?.running == true) setProgress(100, current.progress ?: 0, current.progress == null) }
            .build()
    }

    companion object {
        const val NOTIFICATION_ID = 17842
        private const val CHANNEL = "yang_downloads"
        @Volatile private var instance: YouTubeDownloads? = null
        fun get(context: Context): YouTubeDownloads = instance ?: synchronized(this) {
            instance ?: YouTubeDownloads(context.applicationContext).also { instance = it }
        }
    }
}

private val downloadSymbols = Regex("[\\p{So}\\p{Sk}\\x{FE0F}\\x{200D}\\x{20E3}]+")
private val titleNoise = Regex(
    """(?i)(?:\s*[\[({]\s*|(?:\s*[-–—|·•]+\s*|\s+)|^)(?:official\s+music\s+video|official\s+lyric\s+video|official\s+visualizer|official\s+video|official\s+audio|music\s+video|lyric\s+video|visualizer|video\s+musical\s+oficial|video\s+oficial|audio\s+oficial|letra\s+oficial|video\s+con\s+letra|con\s+letra|lyrics?|letra|audio|video|4k\s*remaster(?:ed)?|hd\s*remaster(?:ed)?|4k|hd|hq|explicit|clean|prod\.?\s+by\s+[^\[\]()|]+)\s*[\])}]?\s*$"""
)
private val trailingPipeNoise = Regex("""\s*\|\s*[^|]+$""")
private val featuringBracket = Regex("""(?i)\s*[\[({]\s*(?:feat\.?|ft\.?|featuring|with|con)\s+[^\[\](){}]+[\])}]""")
private val featuringInline = Regex("""(?i)\s+(?:feat\.?|ft\.?|featuring)\s+.+$""")
private val videoHintRegex = Regex("""(?i)\b(?:video|mv|clip|visual(?:izer)?|oficial|official|live|en\s+vivo|session|sesión)\b""")
private val channelNoiseSuffix = Regex("""(?i)(?:\s*[-–—]\s*topic|\s+official(?:\s+channel)?|\s+music|\s+tv|\s*vevo)$""")
private val artistSplitRegex = Regex("""(?i)\s*(?:,|&|\bx\b|\bvs\.?\b|\bfeat\.?\b|\bft\.?\b|\bfeaturing\b|\band\b|\by\b|\bcon\b|\bwith\b|/|\+)\s*""")

internal data class ParsedDownloadTrack(val title: String, val artist: String)

internal fun cleanDownloadTitle(value: String): String {
    var title = value.replace(downloadSymbols, " ").replace(Regex("\\s+"), " ").trim()
    while (true) {
        val cleaned = title
            .replace(titleNoise, "")
            .replace(trailingPipeNoise, "")
            .trim(' ', '-', '–', '—', '|', '·', '•')
        if (cleaned == title) return title.ifBlank { value.trim() }
        title = cleaned
    }
}

internal fun cleanDownloadArtist(value: String): String =
    value.substringBefore(" • ").substringBefore(" · ")
        .replace(downloadSymbols, " ")
        .replace(channelNoiseSuffix, "")
        .replace(Regex("\\s+"), " ")
        .trim()

internal fun parseDownloadTrackInfo(rawTitle: String, rawArtist: String): ParsedDownloadTrack {
    val cleanedTitle = cleanDownloadTitle(rawTitle)
    val cleanedArtist = cleanDownloadArtist(rawArtist)
    val separators = listOf(" - ", " – ", " — ")
    for (sep in separators) {
        val idx = cleanedTitle.indexOf(sep)
        if (idx > 0 && idx + sep.length < cleanedTitle.length) {
            val left = cleanedTitle.substring(0, idx).trim()
            val right = cleanedTitle.substring(idx + sep.length).trim()
            if (left.isNotBlank() && right.isNotBlank()) {
                val normArtist = normalized(cleanedArtist)
                val normLeft = normalized(left)
                val normRight = normalized(right)
                return if (normArtist.isNotEmpty() && artistMatches(normRight, normArtist) && !artistMatches(normLeft, normArtist)) {
                    ParsedDownloadTrack(title = left, artist = right)
                } else {
                    ParsedDownloadTrack(title = right, artist = left)
                }
            }
        }
    }
    return ParsedDownloadTrack(title = cleanedTitle, artist = cleanedArtist)
}

internal fun buildDownloadMetadataQueries(song: Song): List<String> {
    val parsed = parseDownloadTrackInfo(song.title, song.artist)
    val cleanTitle = cleanDownloadTitle(song.title)
    val coreTitle = stripFeaturing(parsed.title).ifBlank { parsed.title }
    val cleanArtist = cleanDownloadArtist(song.artist)
    val primaryParsedArtist = splitArtists(parsed.artist).firstOrNull().orEmpty()
    val queries = linkedSetOf<String>()

    fun addQuery(vararg parts: String) {
        val q = parts.map { it.trim() }.filter { it.isNotBlank() }.joinToString(" ").replace(Regex("\\s+"), " ").trim()
        if (q.length >= 2) queries.add(q)
    }

    if (parsed.artist.isNotBlank() && parsed.title.isNotBlank()) {
        addQuery(coreTitle, primaryParsedArtist.ifBlank { parsed.artist })
    }
    val titleKey = normalized(cleanTitle)
    val artistKey = normalized(cleanArtist)
    if (artistKey.isNotEmpty() && !titleKey.contains(artistKey)) {
        addQuery(cleanTitle, cleanArtist)
    } else {
        addQuery(cleanTitle)
    }
    if (coreTitle.isNotBlank()) addQuery(coreTitle)
    if (cleanTitle.isNotBlank()) addQuery(cleanTitle)
    return queries.toList()
}

internal fun pickBestDownloadedMatch(song: Song, candidates: List<MetadataMatch>): MetadataMatch? =
    candidates
        .mapNotNull { candidate -> scoreDownloadedMatch(song, candidate)?.let { score -> candidate to score } }
        .maxByOrNull { it.second }
        ?.first

internal fun matchesDownloadedTrack(song: Song, candidate: MetadataMatch): Boolean =
    scoreDownloadedMatch(song, candidate) != null

private fun scoreDownloadedMatch(song: Song, candidate: MetadataMatch): Int? {
    if (song.durationMs <= 0 || candidate.durationMs <= 0) return null
    val durationDiff = abs(song.durationMs - candidate.durationMs)
    val looksLikeVideo = videoHintRegex.containsMatchIn(song.title)
    val maxDurationDiff = if (looksLikeVideo) 20_000L else 4_000L
    if (durationDiff > maxDurationDiff) return null

    val candArtist = normalized(candidate.artist)
    val candTrack = normalized(candidate.title)
    val candTrackCore = normalized(stripFeaturing(candidate.title))
    if (candArtist.isEmpty() || candTrack.isEmpty()) return null

    val parsed = parseDownloadTrackInfo(song.title, song.artist)
    val rawTitle = normalized(song.title)
    val cleanTitle = normalized(cleanDownloadTitle(song.title))
    val parsedTitle = normalized(parsed.title)
    val parsedTitleCore = normalized(stripFeaturing(parsed.title))
    val sourceArtists = listOf(parsed.artist, cleanDownloadArtist(song.artist))
        .map(::normalized)
        .filter { it.isNotBlank() }
        .distinct()

    val artistMatched = sourceArtists.any { artistMatches(it, candArtist) } ||
        rawTitle == "$candArtist $candTrack" ||
        cleanTitle == "$candArtist $candTrack" ||
        (cleanTitle.startsWith("$candArtist ") && cleanTitle.removePrefix("$candArtist ").let { it == candTrack || it == candTrackCore }) ||
        (cleanTitle.endsWith(" $candArtist") && cleanTitle.removeSuffix(" $candArtist").let { it == candTrack || it == candTrackCore })

    if (!artistMatched) return null

    val titleScore = when {
        parsedTitle == candTrack || cleanTitle == candTrack || rawTitle == candTrack -> 100
        parsedTitleCore.isNotEmpty() && (parsedTitleCore == candTrackCore || parsedTitleCore == candTrack) -> 92
        cleanTitle == "$candArtist $candTrack" || cleanTitle == "$candTrack $candArtist" -> 90
        rawTitle == "$candArtist $candTrack" -> 88
        parsedTitleCore.length >= 4 && candTrackCore.length >= 4 &&
            (parsedTitleCore.contains(candTrackCore) || candTrackCore.contains(parsedTitleCore)) -> 78
        tokenOverlap(parsedTitleCore.ifEmpty { cleanTitle }, candTrackCore.ifEmpty { candTrack }) >= 0.80 -> 72
        else -> return null
    }

    val durationPenalty = (durationDiff / 500L).toInt()
    val artworkBonus = if (candidate.artwork.isNotBlank()) 4 else 0
    val syncedBonus = if (candidate.synced) 6 else 0
    return titleScore + artworkBonus + syncedBonus - durationPenalty
}

private fun stripFeaturing(value: String): String =
    value.replace(featuringBracket, "").replace(featuringInline, "").replace(Regex("\\s+"), " ").trim()

private fun splitArtists(value: String): List<String> =
    value.split(artistSplitRegex).map { it.trim() }.filter { it.isNotBlank() }

private fun artistMatches(source: String, candidate: String): Boolean {
    if (source.isEmpty() || candidate.isEmpty()) return false
    if (source == candidate) return true
    val sourceParts = splitArtists(source).map(::normalized).filter { it.isNotBlank() }
    val candParts = splitArtists(candidate).map(::normalized).filter { it.isNotBlank() }
    if (sourceParts.any { sp -> candParts.any { cp -> sp == cp } }) return true
    val compactSource = source.replace(" ", "")
    val compactCand = candidate.replace(" ", "")
    if (compactSource == compactCand) return true
    if (compactCand.length >= 4 && compactSource.startsWith(compactCand) && compactSource.endsWith("vevo")) return true
    return false
}

private fun tokenOverlap(a: String, b: String): Double {
    val ta = a.split(' ').filter { it.length > 1 }.toSet()
    val tb = b.split(' ').filter { it.length > 1 }.toSet()
    if (ta.isEmpty() || tb.isEmpty()) return 0.0
    val common = ta.intersect(tb).size
    return common.toDouble() / maxOf(ta.size, tb.size).toDouble()
}

private fun normalized(value: String) = Normalizer.normalize(value.lowercase(Locale.ROOT), Normalizer.Form.NFD)
    .replace(Regex("\\p{M}+"), "").replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
