package com.yang.player.data

import com.yang.player.model.AudioFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ListeningStatsSourceTest {

    @Test
    fun resolvedSourceHonorsExplicitTagAndLegacyIds() {
        val explicitYt = TrackListeningStats(source = "YOUTUBE")
        assertEquals(ListeningSource.YOUTUBE, explicitYt.resolvedSource("any"))

        val explicitNav = TrackListeningStats(source = "NAVIDROME")
        assertEquals(ListeningSource.NAVIDROME, explicitNav.resolvedSource("any"))

        val explicitLocal = TrackListeningStats(source = "LOCAL")
        assertEquals(ListeningSource.LOCAL, explicitLocal.resolvedSource("yt:abc12345678"))

        // Legacy entries without explicit source tag
        val empty = TrackListeningStats()
        assertEquals(ListeningSource.YOUTUBE, empty.resolvedSource("yt:abc12345678"))
        assertEquals(ListeningSource.NAVIDROME, empty.resolvedSource("${ServerLibrary.SCHEME}://track/42"))
        assertEquals(ListeningSource.LOCAL, empty.resolvedSource("1024"))

        val byUri = TrackListeningStats(mediaUri = "yangyoutube://watch/abc12345678")
        assertEquals(ListeningSource.YOUTUBE, byUri.resolvedSource("custom"))
    }

    @Test
    fun toSongOrNullReconstructsPlayableSnapshot() {
        val incomplete = TrackListeningStats(title = "Only Title")
        assertNull(incomplete.toSongOrNull("yt:abc12345678"))

        val ytStats = TrackListeningStats(
            playCount = 3,
            listenedMs = 180_000L,
            title = "Track YT",
            artist = "Artist YT",
            album = "YouTube",
            durationMs = 200_000L,
            mediaUri = "yangyoutube://watch/abc12345678",
            artworkUri = "https://i.ytimg.com/vi/abc12345678/hqdefault.jpg",
            source = "YOUTUBE"
        )
        val song = ytStats.toSongOrNull("yt:abc12345678")
        assertNotNull(song)
        assertEquals("Track YT", song!!.title)
        assertEquals("Artist YT", song.artist)
        assertEquals(AudioFormat.M4A, song.format)
        assertTrue(song.isOnline)
    }
}
