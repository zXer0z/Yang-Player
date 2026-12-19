package com.yang.player.lyrics

import android.content.Context
import android.net.Uri
import android.util.LruCache
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.MetadataRetriever
import androidx.media3.extractor.metadata.flac.VorbisComment
import androidx.media3.extractor.metadata.id3.BinaryFrame
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import com.yang.player.model.Song
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

@UnstableApi
class LyricsRepository(context: Context) {
    private val context = context.applicationContext
    private val preferences = context.getSharedPreferences("lyrics_files", Context.MODE_PRIVATE)
    private val languagePreferences = context.getSharedPreferences("lyrics_languages", Context.MODE_PRIVATE)
    private val offsetPreferences = context.getSharedPreferences("lyrics_offsets_v1", Context.MODE_PRIVATE)
    private val providerPreferences = context.getSharedPreferences("lyrics_providers_v1", Context.MODE_PRIVATE)
    private val suppressedPreferences = context.getSharedPreferences("lyrics_suppressed_v1", Context.MODE_PRIVATE)

    fun preferredLanguage(song: Song): LyricsLanguage? =
        languagePreferences.getString(song.id, null)?.let { saved -> LyricsLanguage.entries.firstOrNull { it.name == saved } }

    fun setPreferredLanguage(song: Song, language: LyricsLanguage) {
        languagePreferences.edit().putString(song.id, language.name).apply()
    }

    fun getOffsetMs(song: Song): Long =
        offsetPreferences.getLong(song.id, pathKey(song)?.let { offsetPreferences.getLong(it, 0L) } ?: 0L)
            .coerceIn(-10_000L, 10_000L)

    fun setOffsetMs(song: Song, offsetMs: Long) {
        val clamped = offsetMs.coerceIn(-10_000L, 10_000L)
        val editor = offsetPreferences.edit().putLong(song.id, clamped)
        pathKey(song)?.let { editor.putLong(it, clamped) }
        editor.apply()
    }

    private fun savedProvider(song: Song): String? =
        providerPreferences.getString(song.id, null) ?: pathKey(song)?.let { providerPreferences.getString(it, null) }

    private fun saveProvider(song: Song, provider: String) {
        val editor = providerPreferences.edit().putString(song.id, provider)
        pathKey(song)?.let { editor.putString(it, provider) }
        editor.apply()
    }

    private fun isAutoSuppressed(song: Song): Boolean =
        suppressedPreferences.getBoolean(song.id, false) ||
            pathKey(song)?.let { suppressedPreferences.getBoolean(it, false) } == true

    private fun setAutoSuppressed(song: Song, suppressed: Boolean) {
        val editor = suppressedPreferences.edit()
        if (suppressed) {
            editor.putBoolean(song.id, true)
            pathKey(song)?.let { editor.putBoolean(it, true) }
        } else {
            editor.remove(song.id)
            pathKey(song)?.let { editor.remove(it) }
        }
        editor.apply()
    }

    private fun pathKey(song: Song): String? =
        song.dataPath.trim().takeIf { it.isNotBlank() }?.let { "path:$it" }

    private fun savedLyricsUri(song: Song): String? =
        preferences.getString(song.id, null) ?: pathKey(song)?.let { preferences.getString(it, null) }

    suspend fun load(song: Song): LyricsDocument? {
        val key = "${song.id}:${song.mediaUri}"
        synchronized(cache) { cache.get(key) }?.let { return it }
        val candidates = mutableListOf<LyricsDocument>()
        withContext(Dispatchers.IO) {
            savedLyricsUri(song)?.let { uri ->
                val label = savedProvider(song) ?: "Archivo local"
                safely { context.contentResolver.openInputStream(Uri.parse(uri))?.use { parseStream(it, song.durationMs) } }
                    ?.copy(provider = label)
                    ?.let(candidates::add)
            }
            if (candidates.isEmpty() && song.dataPath.isNotBlank()) {
                val audio = File(song.dataPath)
                val parent = audio.parentFile
                val base = audio.nameWithoutExtension
                parent?.listFiles()?.filter {
                    it.nameWithoutExtension.equals(base, true) && it.extension.lowercase() in setOf("lrc", "ttml", "srt", "txt")
                }?.take(8)?.forEach { file ->
                    safely { file.inputStream().use { parseStream(it, song.durationMs) } }
                        ?.copy(provider = "Archivo local")
                        ?.let(candidates::add)
                }
            }
        }
        // An explicitly selected file or saved online lyrics takes precedence over embedded tags.
        if (hasCustomLyrics(song) && candidates.isNotEmpty()) return selectLyrics(candidates)?.also {
            synchronized(cache) { cache.put(key, it) }
        }
        if (song.mediaUri.startsWith(com.yang.player.data.ServerLibrary.SCHEME)) {
            val remote = withContext(Dispatchers.IO) {
                safely {
                    com.yang.player.data.ServerLibrary.lyrics(context, song.mediaUri, song.artist, song.title)
                        .mapNotNull { source ->
                            safely {
                                LyricsParser.parse(source.value, song.durationMs, LyricsLanguage.fromTag(source.language))
                                    ?.copy(provider = "Navidrome")
                            }
                        }
                }
            }
            candidates.addAll(remote.orEmpty())
            selectLyrics(candidates)?.let {
                synchronized(cache) { cache.put(key, it) }
                return it
            }
        } else if (!song.isOnline) {
            try {
                withTimeout(10_000) {
                    val tracks = withContext(Dispatchers.Main) {
                        MetadataRetriever.retrieveMetadata(context, MediaItem.fromUri(song.mediaUri)).await()
                    }
                    for (group in 0 until tracks.length) {
                        val formats = tracks[group]
                        for (format in 0 until formats.length) {
                            val metadata = formats.getFormat(format).metadata ?: continue
                            for (entryIndex in 0 until metadata.length()) {
                                val entry = metadata[entryIndex]
                                val parsed = safely {
                                    when (entry) {
                                        is VorbisComment -> if (isLyricsKey(entry.key)) LyricsParser.parse(entry.value, song.durationMs) else null
                                        is TextInformationFrame -> if (isLyricsKey(entry.id) || isLyricsKey(entry.description.orEmpty())) {
                                            LyricsParser.parse(entry.values.joinToString("\n"), song.durationMs)
                                        } else null
                                        is BinaryFrame -> when (entry.id) {
                                            "USLT", "ULT" -> LyricsParser.parseId3Lyrics(entry.data, false, song.durationMs)
                                            "SYLT", "SLT" -> LyricsParser.parseId3Lyrics(entry.data, true, song.durationMs)
                                            else -> null
                                        }
                                        else -> null
                                    }
                                }
                                parsed?.copy(provider = "Incrustada")?.let(candidates::add)
                            }
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                // A song change must cancel extraction instead of attaching stale lyrics.
                if (cancelled !is kotlinx.coroutines.TimeoutCancellationException) throw cancelled
            } catch (_: Exception) { /* Available sidecars can still be used. */ }
        }
        selectLyrics(candidates)?.let {
            synchronized(cache) { cache.put(key, it) }
            return it
        }
        // Auto-fetch across multi-provider registry for Local, Navidrome, AND YouTube unless user removed lyrics.
        if (!isAutoSuppressed(song)) {
            val best = safely { OnlineLyricsProviders.fetchBest(song) }
            if (best != null) {
                val saved = safely { saveOnline(song, best.lyrics, best.provider) }
                if (saved != null) return saved
                return safely { LyricsParser.parse(best.lyrics, song.durationMs)?.copy(provider = best.provider) }
            }
        }
        return null
    }

    suspend fun searchOnlineProviders(song: Song, queryOverride: String? = null): List<OnlineLyricsResult> =
        OnlineLyricsProviders.searchAll(song, queryOverride)

    suspend fun importFile(song: Song, uri: Uri): LyricsDocument = withContext(Dispatchers.IO) {
        val document = context.contentResolver.openInputStream(uri)?.use { parseStream(it, song.durationMs) }
            ?.copy(provider = "Archivo local")
            ?: throw IllegalArgumentException("El archivo no contiene letras legibles")
        val editor = preferences.edit().putString(song.id, uri.toString())
        pathKey(song)?.let { editor.putString(it, uri.toString()) }
        editor.apply()
        saveProvider(song, "Archivo local")
        setAutoSuppressed(song, false)
        synchronized(cache) { cache.put("${song.id}:${song.mediaUri}", document) }
        document
    }

    fun hasCustomLyrics(song: Song): Boolean {
        return preferences.contains(song.id) || pathKey(song)?.let(preferences::contains) == true
    }

    suspend fun removeLyrics(song: Song): Unit = withContext(Dispatchers.IO) {
        val editor = preferences.edit().remove(song.id)
        pathKey(song)?.let(editor::remove)
        editor.apply()
        val pEditor = providerPreferences.edit().remove(song.id)
        pathKey(song)?.let(pEditor::remove)
        pEditor.apply()
        setAutoSuppressed(song, true)
        val hash = java.security.MessageDigest.getInstance("SHA-256").digest(song.mediaUri.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        val file = File(context.filesDir, "online_lyrics/$hash.lrc")
        if (file.exists()) file.delete()
        synchronized(cache) { cache.remove("${song.id}:${song.mediaUri}") }
    }

    suspend fun loadRawText(song: Song): String? = withContext(Dispatchers.IO) {
        savedLyricsUri(song)?.let { uriStr ->
            safely { context.contentResolver.openInputStream(Uri.parse(uriStr))?.use { it.readBytes().toString(Charsets.UTF_8) } }
        }
    }

    /** Saves downloaded online lyrics with provider attribution. */
    suspend fun saveOnline(song: Song, text: String, provider: String = "Online"): LyricsDocument = withContext(Dispatchers.IO) {
        require(text.toByteArray(Charsets.UTF_8).size <= 2 * 1024 * 1024) { "La letra es demasiado grande." }
        val document = LyricsParser.parse(text, song.durationMs)?.copy(provider = provider)
            ?: throw IllegalArgumentException("La letra recibida no es válida.")
        val hash = java.security.MessageDigest.getInstance("SHA-256").digest(song.mediaUri.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        val file = File(context.filesDir, "online_lyrics/$hash.lrc")
        file.parentFile!!.mkdirs()
        com.yang.player.data.OnlineMetadata.writeAtomic(file, text.toByteArray(Charsets.UTF_8))
        val editor = preferences.edit().putString(song.id, Uri.fromFile(file).toString())
        pathKey(song)?.let { editor.putString(it, Uri.fromFile(file).toString()) }
        require(editor.commit()) { "No se pudo guardar la letra." }
        saveProvider(song, provider)
        setAutoSuppressed(song, false)
        synchronized(cache) { cache.put("${song.id}:${song.mediaUri}", document) }
        document
    }

    private fun parseStream(input: InputStream, durationMs: Long): LyricsDocument? {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            require(output.size() + count <= 2 * 1024 * 1024) { "El archivo de letras es demasiado grande" }
            output.write(buffer, 0, count)
        }
        val bytes = output.toByteArray()
        val charset = when {
            bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() -> Charsets.UTF_16LE
            bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() -> Charsets.UTF_16BE
            else -> Charsets.UTF_8
        }
        return LyricsParser.parse(bytes.toString(charset), durationMs)
    }

    private fun isLyricsKey(key: String) = key.uppercase().let { it.contains("LYRIC") || it in setOf("USLT", "SYLT", "TTML", "LRC", "©LYR") }
    private fun selectLyrics(candidates: List<LyricsDocument>): LyricsDocument? {
        val primary = candidates.maxByOrNull(::quality) ?: return null
        if (primary.language == null || primary.translation != null) return primary
        val alternate = candidates
            .filter { it.language != null && it.language != primary.language }
            .maxByOrNull(::quality)
        return if (alternate == null) primary else primary.copy(translation = alternate.copy(translation = null))
    }
    private fun quality(document: LyricsDocument) = when { document.enhanced -> 3; document.synchronized -> 2; else -> 1 }
    private inline fun <T> safely(block: () -> T): T? = try { block() } catch (_: Exception) { null }

    companion object { private val cache = LruCache<String, LyricsDocument>(8) }
}

private suspend fun <T> ListenableFuture<T>.await(): T = suspendCancellableCoroutine { continuation ->
    addListener({
        try { continuation.resume(get()) } catch (error: Exception) { continuation.resumeWithException(error) }
    }, MoreExecutors.directExecutor())
    continuation.invokeOnCancellation { cancel(true) }
}
