package com.yang.player.lyrics

import android.net.Uri
import android.util.Base64
import com.yang.player.model.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.math.abs

data class OnlineLyricsResult(
    val id: String,
    val provider: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val lyrics: String,
    val synced: Boolean
)

/**
 * Multi-provider lyrics resolver inspired by Mochy-Music (GPL-3.0).
 * Queries LRCLIB (exact + search), KuGou, SimpMusic, and Lyrics.ovh in parallel
 * with strict timeouts and isolated per-provider error handling.
 */
object OnlineLyricsProviders {
    private const val CONNECT_TIMEOUT_MS = 6_000
    private const val READ_TIMEOUT_MS = 8_000
    private const val MAX_BYTES = 2 * 1024 * 1024
    private const val USER_AGENT = "YangPlayer/1.0 (https://github.com/yang-player)"

    private val BRACKET_NOISE = Regex(
        "\\s*[\\(\\[]\\s*(official\\s*(music\\s*)?(video|audio|lyric(s)?|visualizer|mv|hd|4k)|" +
            "video\\s*oficial|audio\\s*oficial|letra(s)?|lyric(s)?\\s*video|lyrics|" +
            "remaster(ed)?(\\s*\\d{4})?|radio\\s*edit|single\\s*version|explicit|clean|" +
            "feat\\.?[^\\)\\]]*|ft\\.?[^\\)\\]]*|prod\\.?[^\\)\\]]*)\\s*[\\)\\]]",
        RegexOption.IGNORE_CASE
    )
    private val FEAT_SUFFIX = Regex("\\s+(feat\\.|ft\\.|featuring)\\s+.*$", RegexOption.IGNORE_CASE)
    private val TOPIC_SUFFIX = Regex("\\s*-\\s*Topic$", RegexOption.IGNORE_CASE)
    private val VEVO_SUFFIX = Regex("VEVO$", RegexOption.IGNORE_CASE)
    private val MULTI_SPACE = Regex("\\s+")
    private val YT_VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")

    fun cleanTitle(raw: String): String {
        var s = raw.trim()
        // Strip leading "Artist - Title" only when nothing else removes noise? Keep conservative:
        s = BRACKET_NOISE.replace(s, "")
        s = FEAT_SUFFIX.replace(s, "")
        s = MULTI_SPACE.replace(s, " ").trim().trim('-', '–', '—')
        return s.ifBlank { raw.trim() }
    }

    fun cleanArtist(raw: String): String {
        var s = raw.trim()
        if (s.equals("<unknown>", ignoreCase = true) || s.equals("Unknown Artist", ignoreCase = true) ||
            s.equals("Artista desconocido", ignoreCase = true) || s.equals("Unknown", ignoreCase = true)
        ) return ""
        s = TOPIC_SUFFIX.replace(s, "")
        s = VEVO_SUFFIX.replace(s, "")
        s = s.split(",", ";", " & ", " x ", " feat.", " ft.", ignoreCase = true).firstOrNull().orEmpty()
        s = MULTI_SPACE.replace(s, " ").trim()
        return s
    }

    private fun extractYouTubeVideoId(song: Song): String? {
        if (!song.isOnline) return null
        val uri = runCatching { Uri.parse(song.mediaUri) }.getOrNull() ?: return null
        val seg = uri.lastPathSegment.orEmpty()
        if (YT_VIDEO_ID.matches(seg)) return seg
        val v = uri.getQueryParameter("v").orEmpty()
        return v.takeIf { YT_VIDEO_ID.matches(it) }
    }

    suspend fun searchAll(song: Song, queryOverride: String? = null): List<OnlineLyricsResult> =
        withContext(Dispatchers.IO) {
            val cleanedTitle = cleanTitle(song.title)
            val cleanedArtist = cleanArtist(song.artist)
            val query = queryOverride?.trim()?.takeIf { it.length >= 2 }
                ?: listOf(cleanedTitle, cleanedArtist).filter { it.isNotBlank() }.joinToString(" ")
            if (query.length < 2) return@withContext emptyList()
            val videoId = if (queryOverride == null) extractYouTubeVideoId(song) else null
            val targetDurationMs = song.durationMs

            val groups = coroutineScope {
                listOf(
                    async {
                        if (queryOverride == null && cleanedTitle.isNotBlank() && cleanedArtist.isNotBlank()) {
                            searchLrcLibExact(cleanedTitle, cleanedArtist, song.album, targetDurationMs)
                        } else emptyList()
                    },
                    async { searchLrcLib(query) },
                    async { searchKuGou(query, targetDurationMs) },
                    async { searchSimpMusic(videoId, query) },
                    async {
                        if (cleanedTitle.isNotBlank()) {
                            searchLyricsOvh(cleanedArtist.ifBlank { query.substringBefore(' ') }, cleanedTitle, queryOverride)
                        } else emptyList()
                    }
                ).awaitAll()
            }

            groups.flatten()
                .filter { it.lyrics.isNotBlank() }
                .distinctBy { "${it.provider}:${it.id}:${it.lyrics.hashCode()}" }
                .sortedWith(
                    compareByDescending<OnlineLyricsResult> { it.synced }
                        .thenBy { providerPriority(it.provider) }
                        .thenBy {
                            if (targetDurationMs > 0L && it.durationMs > 0L) abs(targetDurationMs - it.durationMs)
                            else Long.MAX_VALUE / 2
                        }
                )
        }

    suspend fun fetchBest(song: Song): OnlineLyricsResult? = withContext(Dispatchers.IO) {
        val candidates = searchAll(song, null)
        if (candidates.isEmpty()) return@withContext null
        val targetDurationMs = song.durationMs
        val durationMatched = if (targetDurationMs > 0L) {
            candidates.filter { it.durationMs <= 0L || abs(targetDurationMs - it.durationMs) <= 6_000L }
        } else candidates
        val pool = durationMatched.ifEmpty {
            if (targetDurationMs > 0L) candidates.filter { abs(targetDurationMs - it.durationMs) <= 12_000L } else candidates
        }
        pool.firstOrNull { it.synced } ?: pool.firstOrNull()
    }

    private fun providerPriority(provider: String): Int = when (provider) {
        "LRCLIB Exact" -> 0
        "LRCLIB" -> 1
        "SimpMusic" -> 2
        "KuGou" -> 3
        "Lyrics.ovh" -> 4
        else -> 5
    }

    private fun searchLrcLibExact(
        title: String,
        artist: String,
        album: String,
        durationMs: Long
    ): List<OnlineLyricsResult> = runCatching {
        val params = buildList {
            add("track_name=${encode(title)}")
            add("artist_name=${encode(artist)}")
            if (album.isNotBlank() && !album.equals("<unknown>", true)) add("album_name=${encode(album)}")
            if (durationMs > 0L) add("duration=${(durationMs / 1000L).coerceAtLeast(1L)}")
        }.joinToString("&")
        val body = httpGet("https://lrclib.net/api/get?$params") ?: return emptyList()
        val obj = JSONObject(body)
        val synced = obj.optString("syncedLyrics").takeIf { it.isNotBlank() && it != "null" }.orEmpty()
        val plain = obj.optString("plainLyrics").takeIf { it.isNotBlank() && it != "null" }.orEmpty()
        val chosen = synced.ifBlank { plain }
        if (chosen.isBlank()) emptyList() else listOf(
            OnlineLyricsResult(
                id = obj.optString("id", "exact"),
                provider = "LRCLIB Exact",
                title = obj.optString("trackName", title),
                artist = obj.optString("artistName", artist),
                album = obj.optString("albumName", album),
                durationMs = (obj.optDouble("duration", 0.0) * 1000.0).toLong(),
                lyrics = chosen,
                synced = synced.isNotBlank()
            )
        )
    }.getOrDefault(emptyList())

    private fun searchLrcLib(query: String): List<OnlineLyricsResult> = runCatching {
        val body = httpGet("https://lrclib.net/api/search?q=${encode(query)}") ?: return emptyList()
        val arr = JSONArray(body)
        val out = ArrayList<OnlineLyricsResult>(minOf(arr.length(), 15))
        for (i in 0 until minOf(arr.length(), 15)) {
            val obj = arr.optJSONObject(i) ?: continue
            val synced = obj.optString("syncedLyrics").takeIf { it.isNotBlank() && it != "null" }.orEmpty()
            val plain = obj.optString("plainLyrics").takeIf { it.isNotBlank() && it != "null" }.orEmpty()
            val chosen = synced.ifBlank { plain }
            if (chosen.isBlank()) continue
            out += OnlineLyricsResult(
                id = obj.optString("id", i.toString()),
                provider = "LRCLIB",
                title = obj.optString("trackName"),
                artist = obj.optString("artistName"),
                album = obj.optString("albumName"),
                durationMs = (obj.optDouble("duration", 0.0) * 1000.0).toLong(),
                lyrics = chosen,
                synced = synced.isNotBlank()
            )
        }
        out
    }.getOrDefault(emptyList())

    private fun searchKuGou(query: String, durationMs: Long): List<OnlineLyricsResult> = runCatching {
        val durParam = if (durationMs > 0L) "&duration=$durationMs" else ""
        val searchBody = httpGet(
            "https://lyrics.kugou.com/search?ver=1&man=yes&client=pc&keyword=${encode(query)}$durParam"
        ) ?: return emptyList()
        val candidates = JSONObject(searchBody).optJSONArray("candidates") ?: return emptyList()
        val out = ArrayList<OnlineLyricsResult>(3)
        for (i in 0 until minOf(candidates.length(), 3)) {
            val c = candidates.optJSONObject(i) ?: continue
            val id = c.optString("id")
            val accessKey = c.optString("accesskey")
            if (id.isBlank() || accessKey.isBlank()) continue
            val dlBody = httpGet(
                "https://lyrics.kugou.com/download?ver=1&client=pc&id=${encode(id)}&accesskey=${encode(accessKey)}&fmt=lrc&charset=utf8"
            ) ?: continue
            val contentB64 = JSONObject(dlBody).optString("content")
            if (contentB64.isBlank()) continue
            val decoded = runCatching {
                String(Base64.decode(contentB64, Base64.DEFAULT), Charsets.UTF_8)
            }.getOrNull()?.trim().orEmpty()
            if (decoded.isBlank()) continue
            val synced = decoded.contains(Regex("\\[\\d{1,2}:\\d{2}"))
            out += OnlineLyricsResult(
                id = id,
                provider = "KuGou",
                title = c.optString("song"),
                artist = c.optString("singer"),
                album = "",
                durationMs = c.optLong("duration", 0L),
                lyrics = decoded,
                synced = synced
            )
        }
        out
    }.getOrDefault(emptyList())

    private fun searchSimpMusic(videoId: String?, query: String): List<OnlineLyricsResult> = runCatching {
        val out = ArrayList<OnlineLyricsResult>()
        val url = if (!videoId.isNullOrBlank()) {
            "https://api-lyrics.simpmusic.org/v1/${encode(videoId)}"
        } else {
            "https://api-lyrics.simpmusic.org/v1/search?q=${encode(query)}"
        }
        val body = httpGet(url) ?: return emptyList()
        val items = when {
            body.trimStart().startsWith("[") -> JSONArray(body)
            else -> {
                val obj = JSONObject(body)
                obj.optJSONArray("data") ?: JSONArray().put(obj)
            }
        }
        for (i in 0 until minOf(items.length(), 8)) {
            val obj = items.optJSONObject(i) ?: continue
            val synced = obj.optString("syncedLyrics").takeIf { it.isNotBlank() && it != "null" }.orEmpty()
            val plain = obj.optString("plainLyrics").takeIf { it.isNotBlank() && it != "null" }.orEmpty()
            val chosen = synced.ifBlank { plain }
            if (chosen.isBlank()) continue
            val durSec = obj.optDouble("durationSeconds", obj.optDouble("duration", 0.0))
            val durMs = if (durSec > 1000.0) durSec.toLong() else (durSec * 1000.0).toLong()
            out += OnlineLyricsResult(
                id = obj.optString("id", obj.optString("videoId", i.toString())),
                provider = "SimpMusic",
                title = obj.optString("title", obj.optString("trackName")),
                artist = obj.optString("artistName", obj.optString("artist")),
                album = obj.optString("albumName"),
                durationMs = durMs,
                lyrics = chosen,
                synced = synced.isNotBlank()
            )
        }
        out
    }.getOrDefault(emptyList())

    private fun searchLyricsOvh(
        artist: String,
        title: String,
        queryOverride: String?
    ): List<OnlineLyricsResult> = runCatching {
        val (a, t) = if (queryOverride != null) {
            val parts = queryOverride.split("-", "–", limit = 2).map { it.trim() }
            if (parts.size == 2) parts[0] to parts[1] else artist to queryOverride.trim()
        } else artist to title
        if (a.isBlank() || t.isBlank()) return emptyList()
        val body = httpGet("https://api.lyrics.ovh/v1/${encode(a)}/${encode(t)}") ?: return emptyList()
        val lyrics = JSONObject(body).optString("lyrics").trim()
        if (lyrics.isBlank()) emptyList() else listOf(
            OnlineLyricsResult(
                id = "${a.lowercase()}:${t.lowercase()}",
                provider = "Lyrics.ovh",
                title = t,
                artist = a,
                album = "",
                durationMs = 0L,
                lyrics = lyrics,
                synced = false
            )
        )
    }.getOrDefault(emptyList())

    private fun encode(value: String): String = URLEncoder.encode(value.trim().take(200), "UTF-8")

    private fun httpGet(urlString: String): String? {
        val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("Accept", "application/json")
        }
        return try {
            val code = conn.responseCode
            if (code !in 200..299) return null
            conn.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(4096)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > MAX_BYTES) return null
                    out.write(buf, 0, n)
                }
                String(out.toByteArray(), Charsets.UTF_8)
            }
        } finally {
            conn.disconnect()
        }
    }
}
