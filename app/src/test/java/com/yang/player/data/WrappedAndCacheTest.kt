package com.yang.player.data

import com.yang.player.crossmix.TrackMixMeta
import com.yang.player.model.AudioFormat
import com.yang.player.model.Song
import com.yang.player.online.SmartYouTubeCache
import org.junit.Assert.assertEquals
import org.junit.Test

class WrappedAndCacheTest {

    @Test
    fun selectCandidatesPrioritizesFavoriteYouTubeTracksAndExcludesOthers() {
        val profile = ListeningProfile(
            tracks = mapOf(
                "local:1" to TrackListeningStats(playCount = 50, listenedMs = 999_000L, mediaUri = "content://local/1", source = "LOCAL"),
                "yt:played" to TrackListeningStats(playCount = 12, listenedMs = 240_000L, mediaUri = "yangyoutube://watch/played12345", source = "YOUTUBE"),
                "yt:fav" to TrackListeningStats(playCount = 1, listenedMs = 60_000L, mediaUri = "yangyoutube://watch/fav12345678", source = "YOUTUBE"),
                "yt:low" to TrackListeningStats(playCount = 2, listenedMs = 30_000L, mediaUri = "yangyoutube://watch/low12345678", source = "YOUTUBE"),
                "navi:1" to TrackListeningStats(playCount = 30, listenedMs = 500_000L, mediaUri = "yangserver://track/1", source = "NAVIDROME")
            ),
            favoriteIds = setOf("yt:fav", "local:1")
        )

        val picked = SmartYouTubeCache.selectCandidates(profile, maxSongs = 2)
        assertEquals(
            listOf("yangyoutube://watch/fav12345678", "yangyoutube://watch/played12345"),
            picked
        )
    }

    @Test
    fun buildYangWrappedCalculatesTopStatsPersonaAndAvgBpm() {
        val hourly = MutableList(24) { 0L }.apply { this[23] = 3_600_000L; this[14] = 600_000L }
        val profile = ListeningProfile(
            tracks = mapOf(
                "yt:1" to TrackListeningStats(
                    playCount = 10, listenedMs = 2_000_000L, title = "Track A", artist = "Artist X",
                    mediaUri = "yangyoutube://watch/aaaaaaaaaaa", source = "YOUTUBE"
                ),
                "yt:2" to TrackListeningStats(
                    playCount = 6, listenedMs = 1_200_000L, title = "Track B", artist = "Artist X",
                    mediaUri = "yangyoutube://watch/bbbbbbbbbbb", source = "YOUTUBE"
                ),
                "local:1" to TrackListeningStats(
                    playCount = 4, listenedMs = 800_000L, title = "Track C", artist = "Artist Y",
                    mediaUri = "content://local/1", source = "LOCAL"
                )
            ),
            hourlyMs = hourly
        )

        val metaMap = mapOf(
            "yt:1" to TrackMixMeta(120f, "A minor", "8A", null),
            "yt:2" to TrackMixMeta(130f, "C major", "8B", null)
        )
        val summary = buildYangWrapped(
            profile = profile,
            knownSongs = listOf(
                Song(
                    id = "yt:1",
                    title = "Track A",
                    artist = "Artist X",
                    album = "YouTube",
                    durationMs = 200_000L,
                    mediaUri = "yangyoutube://watch/aaaaaaaaaaa",
                    artworkUri = null,
                    format = AudioFormat.M4A
                )
            ),
            mixMetaOf = { metaMap[it.id] },
            year = 2026
        )

        assertEquals("2026", summary.yearLabel)
        assertEquals(4_000_000L, summary.totalMs)
        assertEquals(20L, summary.totalPlays)
        assertEquals(3, summary.uniqueTracks)
        assertEquals(2, summary.uniqueArtists)
        assertEquals(ListeningSource.YOUTUBE, summary.favoriteSource)
        assertEquals("Artist X", summary.topArtist?.name)
        assertEquals("Track A", summary.topTrack?.song?.title)
        assertEquals(23, summary.peakHour)
        assertEquals("Búho Nocturno", summary.personaTitle)
        assertEquals(125, summary.avgBpm)
    }
}
