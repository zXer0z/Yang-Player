package com.yang.player.online

import com.grack.nanojson.JsonArray
import com.grack.nanojson.JsonObject
import com.grack.nanojson.JsonParser
import com.grack.nanojson.JsonWriter
import org.schabi.newpipe.extractor.services.youtube.YoutubeJavaScriptPlayerManager
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.zip.GZIPInputStream

/**
 * Direct InnerTube `VISIONOS` `/youtubei/v1/player` audio resolver.
 *
 * Uses NewPipeExtractor v0.27.1's working `VISIONOS` client profile with a
 * cached `visitorData`, per-request `cpn`, and `n=` throttling-parameter
 * deobfuscation so progressive HTTPS `googlevideo.com` URLs keep playing past
 * 512 KB (~29 s) without PO-token HTTP 403 cutoffs.
 */
internal object InnerTubeAudioClient {
    private const val VISITOR_ID_ENDPOINT = "https://www.youtube.com/youtubei/v1/visitor_id?prettyPrint=false"
    private const val PLAYER_ENDPOINT_BASE = "https://youtubei.googleapis.com/youtubei/v1/player?prettyPrint=false"
    private const val CLIENT_NAME = "VISIONOS"
    private const val CLIENT_VERSION = "1.04"
    private const val DEVICE_MAKE = "Apple"
    private const val DEVICE_MODEL = "RealityDevice17,1"
    private const val OS_NAME = "visionOS"
    private const val OS_VERSION = "26.6.0.23O770"
    private const val PLATFORM = "MOBILE"
    private const val CLIENT_SCREEN = "WATCH"
    private const val CONNECT_TIMEOUT_MS = 4_500
    private const val READ_TIMEOUT_MS = 6_000
    private const val MAX_RESPONSE_BYTES = 4 * 1024 * 1024
    private const val VISITOR_DATA_TTL_MS = 2L * 60 * 60 * 1000L

    data class Result(
        val url: String,
        val userAgent: String,
        val durationMs: Long,
        val itag: String,
        val clientName: String,
        val thumbnailUrl: String?
    )

    private val visitorLock = Any()
    @Volatile private var cachedVisitorData: String? = null
    @Volatile private var cachedVisitorDataExpiresAtMs: Long = 0L

    internal fun visionOsUserAgent(gl: String): String {
        val country = gl.takeIf { it.length == 2 }?.uppercase(Locale.ROOT) ?: "US"
        return "com.google.visionos.youtube/$CLIENT_VERSION($DEVICE_MODEL; U; CPU visionOS 26_6_0 like Mac OS X; $country)"
    }

    internal fun appendCpn(url: String, cpn: String): String {
        if (cpn.isBlank()) return url
        val existing = OnlineAudio.extractQueryParam(url, "cpn")
        if (!existing.isNullOrEmpty()) return url
        val sep = if (url.contains('?')) '&' else '?'
        return "$url${sep}cpn=$cpn"
    }

    @JvmStatic
    fun invalidateVisitorData() {
        synchronized(visitorLock) {
            cachedVisitorData = null
            cachedVisitorDataExpiresAtMs = 0L
        }
    }

    @JvmStatic
    fun warmUp() {
        val start = System.currentTimeMillis()
        try {
            OnlineAudio.init()
            val (hl, gl) = currentLocale()
            val visitor = getOrFetchVisitorData(hl, gl, forceRefresh = false)
            if (visitor != null) {
                logDebug("WarmUp visitorData ready in ${System.currentTimeMillis() - start}ms")
            }
            // Prime base.js and the n-parameter deobfuscator in RAM before the first track click.
            val jsStart = System.currentTimeMillis()
            try {
                YoutubeJavaScriptPlayerManager.getUrlWithThrottlingParameterDeobfuscated(
                    "dQw4w9WgXcQ",
                    "https://rr1.googlevideo.com/videoplayback?n=abcdefghijkl"
                )
                logDebug("WarmUp JS player ready in ${System.currentTimeMillis() - jsStart}ms")
            } catch (error: Exception) {
                logDebug("WarmUp JS player skipped: ${error.javaClass.simpleName}: ${error.message}")
            }
        } catch (error: Exception) {
            logDebug("WarmUp failed: ${error.javaClass.simpleName}: ${error.message}")
        }
    }

    @JvmStatic
    fun resolve(videoId: String, blockedItags: Set<String>, requiredItag: String?): Result? {
        try {
            OnlineAudio.init()
        } catch (error: Exception) {
            logDebug("FastPath init failed for $videoId: ${error.javaClass.simpleName}")
            return null
        }

        val (hl, gl) = currentLocale()
        val ua = visionOsUserAgent(gl)

        repeat(2) { attempt ->
            val forceRefresh = attempt > 0
            val visitorData = getOrFetchVisitorData(hl, gl, forceRefresh) ?: run {
                logDebug("FastPath VISIONOS missing visitorData for $videoId (attempt=$attempt)")
                return null
            }

            val cpn = YoutubeParsingHelper.generateContentPlaybackNonce()
            val t = YoutubeParsingHelper.generateTParameter()
            val endpoint = "$PLAYER_ENDPOINT_BASE&t=$t&id=$videoId"
            val payload = buildRequestBody(videoId, visitorData, cpn, hl, gl)

            val response = try {
                postJson(endpoint, ua, payload)
            } catch (error: Exception) {
                logDebug("FastPath VISIONOS POST failed for $videoId: ${error.javaClass.simpleName}: ${error.message}")
                return null
            }
            if (response == null) {
                invalidateVisitorData()
                return@repeat
            }

            val parsed = parsePlayerResponse(
                json = response,
                blockedItags = blockedItags,
                requiredItag = requiredItag,
                userAgent = ua,
                clientName = CLIENT_NAME
            )
            if (parsed == null) {
                logDebug("FastPath VISIONOS no playable direct audio for $videoId (attempt=$attempt)")
                invalidateVisitorData()
                return@repeat
            }

            return try {
                val deobfuscated = YoutubeJavaScriptPlayerManager
                    .getUrlWithThrottlingParameterDeobfuscated(videoId, parsed.url)
                val finalUrl = appendCpn(deobfuscated, cpn)
                parsed.copy(url = finalUrl)
            } catch (error: Exception) {
                logDebug("FastPath VISIONOS n-deobfuscation failed for $videoId: ${error.javaClass.simpleName}: ${error.message}")
                null
            }
        }
        return null
    }

    private fun currentLocale(): Pair<String, String> {
        val locale = Locale.getDefault()
        val hl = locale.language?.takeIf { it.isNotBlank() } ?: "es"
        val gl = locale.country?.takeIf { it.length == 2 }?.uppercase(Locale.ROOT) ?: "US"
        return hl to gl
    }

    private fun getOrFetchVisitorData(hl: String, gl: String, forceRefresh: Boolean): String? {
        val now = System.currentTimeMillis()
        if (!forceRefresh) {
            val existing = cachedVisitorData
            if (!existing.isNullOrBlank() && now < cachedVisitorDataExpiresAtMs) {
                return existing
            }
        }
        synchronized(visitorLock) {
            val refreshedNow = System.currentTimeMillis()
            if (!forceRefresh) {
                val existing = cachedVisitorData
                if (!existing.isNullOrBlank() && refreshedNow < cachedVisitorDataExpiresAtMs) {
                    return existing
                }
            }
            val ua = visionOsUserAgent(gl)
            val body = buildVisitorRequestBody(hl, gl)
            val response = try {
                postJson(VISITOR_ID_ENDPOINT, ua, body)
            } catch (error: Exception) {
                logDebug("FastPath visitor_id failed: ${error.javaClass.simpleName}: ${error.message}")
                return null
            } ?: return null

            val visitor = try {
                JsonParser.`object`().from(response)
                    .getObject("responseContext")
                    ?.getString("visitorData")
                    ?.takeIf { it.isNotBlank() }
            } catch (_: Exception) {
                null
            } ?: return null

            cachedVisitorData = visitor
            cachedVisitorDataExpiresAtMs = System.currentTimeMillis() + VISITOR_DATA_TTL_MS
            return visitor
        }
    }

    private fun buildVisitorRequestBody(hl: String, gl: String): String {
        val writer = JsonWriter.string()
        writer.`object`()
            .`object`("context")
                .`object`("client")
                    .value("clientName", CLIENT_NAME)
                    .value("clientVersion", CLIENT_VERSION)
                    .value("hl", hl)
                    .value("gl", gl)
                    .value("deviceMake", DEVICE_MAKE)
                    .value("deviceModel", DEVICE_MODEL)
                    .value("osName", OS_NAME)
                    .value("osVersion", OS_VERSION)
                    .value("platform", PLATFORM)
                    .value("clientScreen", CLIENT_SCREEN)
                .end()
            .end()
        .end()
        return writer.done()
    }

    internal fun buildRequestBody(
        videoId: String,
        visitorData: String,
        cpn: String,
        hl: String = "es",
        gl: String = "US"
    ): String {
        val writer = JsonWriter.string()
        writer.`object`()
            .value("videoId", videoId)
            .value("cpn", cpn)
            .value("contentCheckOk", true)
            .value("racyCheckOk", true)
            .`object`("context")
                .`object`("client")
                    .value("clientName", CLIENT_NAME)
                    .value("clientVersion", CLIENT_VERSION)
                    .value("hl", hl)
                    .value("gl", gl)
                    .value("visitorData", visitorData)
                    .value("deviceMake", DEVICE_MAKE)
                    .value("deviceModel", DEVICE_MODEL)
                    .value("osName", OS_NAME)
                    .value("osVersion", OS_VERSION)
                    .value("platform", PLATFORM)
                    .value("clientScreen", CLIENT_SCREEN)
                .end()
            .end()
        .end()
        return writer.done()
    }

    private fun postJson(endpoint: String, userAgent: String, payload: String): String? {
        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            instanceFollowRedirects = true
            doOutput = true
            setRequestProperty("User-Agent", userAgent)
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept-Encoding", "gzip")
            setRequestProperty("X-Goog-Api-Format-Version", "2")
        }
        return try {
            val bytes = payload.toByteArray(StandardCharsets.UTF_8)
            conn.outputStream.use { it.write(bytes) }
            val code = conn.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                logDebug("FastPath VISIONOS HTTP $code for $endpoint")
                return null
            }
            val raw: InputStream = conn.inputStream ?: return null
            val stream = if ("gzip".equals(conn.contentEncoding, ignoreCase = true)) {
                GZIPInputStream(raw)
            } else {
                raw
            }
            stream.use { readUtf8(it, MAX_RESPONSE_BYTES) }
        } finally {
            conn.disconnect()
        }
    }

    private fun readUtf8(input: InputStream, limit: Int): String {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            if (out.size() + n > limit) {
                throw IOException("InnerTube player response exceeded limit")
            }
            out.write(buf, 0, n)
        }
        return out.toString(StandardCharsets.UTF_8.name())
    }

    internal fun parsePlayerResponse(
        json: String,
        blockedItags: Set<String>,
        requiredItag: String?,
        userAgent: String,
        clientName: String
    ): Result? {
        val root = try {
            JsonParser.`object`().from(json)
        } catch (_: Exception) {
            return null
        }

        val status = root.getObject("playabilityStatus")?.getString("status")
        if (status != "OK") return null

        val videoDetails = root.getObject("videoDetails")
        if (videoDetails != null && videoDetails.getBoolean("isLiveContent", false)) {
            return null
        }

        val durationMs = (videoDetails?.getString("lengthSeconds")?.toLongOrNull() ?: 0L).coerceAtLeast(0L) * 1000L
        val thumbnailUrl = extractBestThumbnail(videoDetails?.getObject("thumbnail")?.getArray("thumbnails"))

        val streamingData = root.getObject("streamingData") ?: return null
        val adaptive = streamingData.getArray("adaptiveFormats")
        val progressive = streamingData.getArray("formats")

        var bestUrl: String? = null
        var bestItag: String? = null
        var bestScore = Int.MIN_VALUE

        if (adaptive != null) {
            val match = pickBestFormat(adaptive, blockedItags, requiredItag, allowVideoMp4Fallback = false)
            if (match != null) {
                bestUrl = match.url
                bestItag = match.itag
                bestScore = match.score
            }
        }

        if (bestUrl == null && progressive != null) {
            val match = pickBestFormat(progressive, blockedItags, requiredItag, allowVideoMp4Fallback = true)
            if (match != null && match.score > bestScore) {
                bestUrl = match.url
                bestItag = match.itag
            }
        }

        if (bestUrl == null || bestItag == null) return null

        return Result(
            url = bestUrl,
            userAgent = userAgent,
            durationMs = durationMs,
            itag = bestItag,
            clientName = clientName,
            thumbnailUrl = thumbnailUrl
        )
    }

    private data class ScoredFormat(val url: String, val itag: String, val score: Int)

    private fun pickBestFormat(
        formats: JsonArray,
        blockedItags: Set<String>,
        requiredItag: String?,
        allowVideoMp4Fallback: Boolean
    ): ScoredFormat? {
        var best: ScoredFormat? = null
        for (item in formats) {
            val obj = item as? JsonObject ?: continue
            val directUrl = obj.getString("url")?.takeIf { it.isNotBlank() } ?: continue
            if (!isAllowedMediaUrl(directUrl)) continue

            val mimeType = obj.getString("mimeType").orEmpty().lowercase(Locale.ROOT)
            val isAudio = mimeType.startsWith("audio/")
            val isVideoMp4 = allowVideoMp4Fallback && mimeType.startsWith("video/mp4")
            if (!isAudio && !isVideoMp4) continue

            val itagInt = obj.getInt("itag", 0)
            val itag = if (itagInt > 0) {
                itagInt.toString()
            } else {
                OnlineAudio.extractQueryParam(directUrl, "itag").orEmpty()
            }
            if (itag.isEmpty()) continue

            if (requiredItag != null) {
                if (itag != requiredItag) continue
            } else if (itag in blockedItags) {
                continue
            }

            val score = if (isAudio) scoreAudioFormat(obj, itag, mimeType) else -100_000 + scoreBitrateKbps(obj)
            if (best == null || score > best.score) {
                best = ScoredFormat(directUrl, itag, score)
            }
        }
        return best
    }

    private fun scoreBitrateKbps(obj: JsonObject): Int {
        val avg = obj.getInt("averageBitrate", 0)
        val peak = obj.getInt("bitrate", 0)
        return (if (avg > 0) avg else peak) / 1000
    }

    private fun scoreAudioFormat(obj: JsonObject, itag: String, mimeType: String): Int {
        var score = scoreBitrateKbps(obj)
        score += when (itag) {
            "251" -> 500
            "141" -> 450
            "140" -> 400
            "250" -> 150
            "249" -> 100
            else -> 0
        }

        val audioTrack = if (obj.containsKey("audioTrack")) obj.getObject("audioTrack") else null
        val isOriginalOrDefault = audioTrack == null ||
            audioTrack.isEmpty() ||
            audioTrack.getBoolean("audioIsDefault", false) ||
            audioTrack.getString("id")?.endsWith(".4") == true
        if (isOriginalOrDefault) {
            score += 15_000
        }

        val xtags = obj.getString("xtags").orEmpty().lowercase(Locale.ROOT)
        if (obj.getBoolean("isDrc", false) || xtags.contains("drc")) {
            score -= 3_000
        }

        val channels = obj.getInt("audioChannels", 2)
        if (channels > 2 || mimeType.contains("ec-3") || mimeType.contains("ac-3") || mimeType.contains("iamf")) {
            score -= 20_000
        }

        return score
    }

    private fun isAllowedMediaUrl(rawUrl: String): Boolean {
        val parsed = try {
            URI(rawUrl)
        } catch (_: Exception) {
            return false
        }
        val scheme = parsed.scheme ?: return false
        val host = parsed.host?.lowercase(Locale.ROOT) ?: return false
        return scheme.equals("https", ignoreCase = true) && host.endsWith(".googlevideo.com")
    }

    private fun extractBestThumbnail(thumbnails: JsonArray?): String? {
        if (thumbnails == null) return null
        var bestUrl: String? = null
        var bestWidth = -1
        for (item in thumbnails) {
            val obj = item as? JsonObject ?: continue
            val url = obj.getString("url")?.takeIf { it.isNotBlank() } ?: continue
            val width = obj.getInt("width", 0)
            if (width >= bestWidth) {
                bestWidth = width
                bestUrl = url
            }
        }
        return bestUrl
    }

    private fun logDebug(message: String) {
        try {
            android.util.Log.d("V60Online", message)
        } catch (_: RuntimeException) {
            // Safe when invoked from plain JVM unit tests.
        }
    }
}
