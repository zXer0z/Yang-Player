package com.yang.player.online

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.schabi.newpipe.extractor.Image

class YouTubeArtworkUrlTest {
    @Test
    fun upgradesGoogleUserContentSquareThumbnailsTo1200() {
        assertEquals(
            "https://lh3.googleusercontent.com/abc123=w1200-h1200-l90-rj",
            YouTubeArtworkUrl.upgrade("https://lh3.googleusercontent.com/abc123=w60-h60-l90-rj")
        )
        assertEquals(
            "https://lh3.googleusercontent.com/xyz789=w1200-h1200-l90-rj",
            YouTubeArtworkUrl.upgrade("https://lh3.googleusercontent.com/xyz789=s120-c-k-c0x00ffffff-no-rj")
        )
    }

    @Test
    fun upgradesLowResYtimgWithoutDowngradingMaxRes() {
        assertEquals(
            "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg?sqp=-oay",
            YouTubeArtworkUrl.upgrade("https://i.ytimg.com/vi/dQw4w9WgXcQ/mqdefault.jpg?sqp=-oay")
        )
        assertEquals(
            "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg",
            YouTubeArtworkUrl.upgrade("https://i.ytimg.com/vi/dQw4w9WgXcQ/default.jpg")
        )
        val maxRes = "https://i.ytimg.com/vi/dQw4w9WgXcQ/maxresdefault.jpg"
        assertEquals(maxRes, YouTubeArtworkUrl.upgrade(maxRes))
        assertNull(YouTubeArtworkUrl.upgrade("http://insecure.example.com/cover.jpg"))
    }

    @Test
    fun prefersLargestSquareCoverAndProtectsCachePriority() {
        val images = listOf(
            Image("https://i.ytimg.com/vi/abc/default.jpg", 120, 90, Image.ResolutionLevel.LOW),
            Image("https://i.ytimg.com/vi/abc/hqdefault.jpg", 480, 360, Image.ResolutionLevel.MEDIUM),
            Image("https://lh3.googleusercontent.com/art=w120-h120-l90-rj", 120, 120, Image.ResolutionLevel.LOW)
        )
        assertEquals(
            "https://lh3.googleusercontent.com/art=w1200-h1200-l90-rj",
            YouTubeArtworkUrl.bestFromImages(images)
        )
        assertFalse(
            YouTubeArtworkUrl.isHigherPriority(
                "https://i.ytimg.com/vi/abc/hqdefault.jpg",
                "https://lh3.googleusercontent.com/art=w1200-h1200-l90-rj"
            )
        )
        assertTrue(
            YouTubeArtworkUrl.isHigherPriority(
                "https://lh3.googleusercontent.com/art=w60-h60-l90-rj",
                "https://i.ytimg.com/vi/abc/hqdefault.jpg"
            )
        )
    }
}
