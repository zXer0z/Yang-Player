package com.yang.player.online

import com.yang.player.model.AudioFormat
import com.yang.player.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class OnlineSpeedAndRecommendationsTest {

    @Test
    fun computeExpiryElapsedMsUsesExpireParamUpToFourHours() {
        val nowElapsed = 10_000L
        val nowEpoch = 1_700_000_000L

        // 2 hours remaining -> 2h - 5min safety margin = 115 min
        val twoHoursUrl = "https://rr1.googlevideo.com/videoplayback?itag=251&expire=${nowEpoch + 7200}&clen=123"
        assertEquals(nowElapsed + (7200L - 300L) * 1000L, OnlineAudio.computeExpiryElapsedMs(twoHoursUrl, nowElapsed, nowEpoch))

        // 6 hours remaining -> capped at 4 hours
        val sixHoursUrl = "https://rr1.googlevideo.com/videoplayback?expire=${nowEpoch + 21_600}&itag=140"
        assertEquals(nowElapsed + 4L * 60 * 60 * 1000L, OnlineAudio.computeExpiryElapsedMs(sixHoursUrl, nowElapsed, nowEpoch))

        // Missing or nearly expired -> falls back to 5 min
        val noExpireUrl = "https://rr1.googlevideo.com/videoplayback?itag=140"
        assertEquals(nowElapsed + 5L * 60 * 1000L, OnlineAudio.computeExpiryElapsedMs(noExpireUrl, nowElapsed, nowEpoch))

        val soonExpireUrl = "https://rr1.googlevideo.com/videoplayback?expire=${nowEpoch + 120}"
        assertEquals(nowElapsed + 5L * 60 * 1000L, OnlineAudio.computeExpiryElapsedMs(soonExpireUrl, nowElapsed, nowEpoch))
    }

    @Test
    fun selectFeaturedSongAvoidsLastFeaturedAndRecentTracks() {
        val songs = (1..8).map { onlineSong("yt:id$it", "Title $it", "Artist $it") }
        val recent = setOf("yt:id1", "yt:id2", "yt:id3")
        val last = "yt:id4"

        repeat(20) { attempt ->
            val picked = OnlineCoordinator.selectFeaturedSong(songs, recent, last, Random(attempt))!!
            assertNotEquals(last, picked.id)
            assertTrue("Expected non-recent featured song, got ${picked.id}", picked.id !in recent)
        }

        // If all candidates are recent, still avoids lastFeaturedId.
        val allRecent = songs.mapTo(mutableSetOf()) { it.id }
        val fallback = OnlineCoordinator.selectFeaturedSong(songs, allRecent, last, Random(1))!!
        assertNotEquals(last, fallback.id)
    }

    @Test
    fun selectMusicSeedsIncludesZeroDurationTracksAndCapsOnePerArtist() {
        val history = listOf(
            YouTubeHistoryItem(onlineSong("yt:a1", "Zero Dur 1", "Artist A", durationMs = 0L), 0L),
            YouTubeHistoryItem(onlineSong("yt:a2", "Dup Artist", "Artist A", durationMs = 200_000L), 0L),
            YouTubeHistoryItem(onlineSong("yt:long", "Podcast", "Artist P", durationMs = 900_000L), 0L),
            YouTubeHistoryItem(onlineSong("yt:b1", "Track B", "Artist B", durationMs = 180_000L), 0L),
            YouTubeHistoryItem(onlineSong("yt:c1", "Track C", "Artist C", durationMs = 0L), 0L),
            YouTubeHistoryItem(onlineSong("yt:d1", "Track D", "Artist D", durationMs = 210_000L), 0L)
        )

        val seeds = OnlineCoordinator.selectMusicSeeds(history, Random(42))
        assertEquals(3, seeds.size)
        assertTrue(seeds.none { it.id == "yt:long" })
        val distinctArtists = seeds.map { it.artist.lowercase() }.toSet()
        assertEquals(seeds.size, distinctArtists.size)
    }

    @Test
    fun computeProbeOffsetTestsPastPoTokenCutoff() {
        // Tiny track -> probe at start
        assertEquals(0L, OnlineAudio.computeProbeOffset(300_000L))
        // ~1 MB track -> probe at midpoint
        assertEquals(500_000L, OnlineAudio.computeProbeOffset(1_000_000L))
        // ~3.5 MB track -> probe at midpoint (~1.75 MB), strictly past 1.5 MB cutoff
        assertEquals(1_750_000L, OnlineAudio.computeProbeOffset(3_500_000L))
        // ~2 MB track -> probe at 1.5 MB (1_572_864)
        assertEquals(1_572_864L, OnlineAudio.computeProbeOffset(2_000_000L))
    }

    @Test
    fun defaultOnlineSearchTypeIsSongs() {
        assertEquals(YouTubeSearchType.SONGS, OnlineState().searchType)
    }

    private fun onlineSong(id: String, title: String, artist: String, durationMs: Long = 180_000L): Song =
        Song(
            id = id,
            title = title,
            artist = artist,
            album = "YouTube",
            durationMs = durationMs,
            mediaUri = "yangyoutube://watch/${id.removePrefix("yt:")}",
            artworkUri = null,
            format = AudioFormat.M4A
        )
}
