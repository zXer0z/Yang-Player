package com.yang.player.online

import org.schabi.newpipe.extractor.Image
import java.net.URI
import java.util.Locale

/** Selects the highest-resolution YouTube/Google thumbnail and upgrades low-res CDN size tokens. */
object YouTubeArtworkUrl {
    private val GOOGLE_HOSTS = setOf("lh3.googleusercontent.com", "yt3.googleusercontent.com", "yt3.ggpht.com")
    private val YT_IMG_HOSTS = setOf("i.ytimg.com", "i9.ytimg.com", "img.youtube.com")

    private val GOOGLE_SIZE_REGEX = Regex("=(?:w\\d+-h\\d+|s\\d+)[^/?#]*$")
    private val YT_LOW_QUALITY_REGEX = Regex("/(default|mqdefault)(_[a-z]+)?\\.(jpg|webp)(\\?.*)?$", RegexOption.IGNORE_CASE)
    private val YT_HQ_REGEX = Regex("/(hqdefault|sddefault|hq720|maxresdefault)", RegexOption.IGNORE_CASE)

    @JvmStatic
    fun upgrade(url: String?): String? {
        val raw = url?.trim()?.takeIf { it.startsWith("https://", ignoreCase = true) } ?: return null
        val host = runCatching { URI(raw).host?.lowercase(Locale.ROOT) }.getOrNull() ?: return raw

        if (host in GOOGLE_HOSTS || host.endsWith(".googleusercontent.com")) {
            return if (GOOGLE_SIZE_REGEX.containsMatchIn(raw)) {
                raw.replace(GOOGLE_SIZE_REGEX, "=w1200-h1200-l90-rj")
            } else {
                raw
            }
        }

        if (host in YT_IMG_HOSTS) {
            return YT_LOW_QUALITY_REGEX.replace(raw) { match ->
                val ext = match.groupValues[3]
                val query = match.groupValues[4]
                "/hqdefault.$ext$query"
            }
        }

        return raw
    }

    @JvmStatic
    fun bestFromImages(images: List<Image>?): String? {
        if (images.isNullOrEmpty()) return null
        var bestUrl: String? = null
        var bestScore = Long.MIN_VALUE

        images.forEachIndexed { index, img ->
            val raw = img.url?.takeIf { it.startsWith("https://", ignoreCase = true) } ?: return@forEachIndexed
            val host = runCatching { URI(raw).host?.lowercase(Locale.ROOT) }.getOrNull().orEmpty()
            val w = img.width
            val h = img.height
            var score = when {
                w > 0 && h > 0 -> w.toLong() * h.toLong()
                w > 0 -> w.toLong() * w.toLong()
                else -> ((img.estimatedResolutionLevel?.ordinal ?: 0) + 1).toLong() * 50_000L + index * 100L
            }
            if (host in GOOGLE_HOSTS || host.endsWith(".googleusercontent.com")) {
                score += 2_000_000L
            }
            if (score >= bestScore) {
                bestScore = score
                bestUrl = raw
            }
        }
        return upgrade(bestUrl)
    }

    @JvmStatic
    fun isHigherPriority(candidate: String?, existing: String?): Boolean {
        val next = upgrade(candidate) ?: return false
        val current = existing?.takeIf { it.startsWith("https://", ignoreCase = true) } ?: return true
        return tierScore(next) >= tierScore(current)
    }

    private fun tierScore(url: String): Int {
        val host = runCatching { URI(url).host?.lowercase(Locale.ROOT) }.getOrNull().orEmpty()
        return when {
            host in GOOGLE_HOSTS || host.endsWith(".googleusercontent.com") -> 100
            YT_HQ_REGEX.containsMatchIn(url) -> 50
            else -> 10
        }
    }
}
