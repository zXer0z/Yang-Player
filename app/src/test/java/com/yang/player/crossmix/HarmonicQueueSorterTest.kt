package com.yang.player.crossmix

import com.yang.player.model.AudioFormat
import com.yang.player.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HarmonicQueueSorterTest {

    @Test
    fun camelotCodeMapsStandardKeysAccurately() {
        assertEquals("8B", Harmony.camelotCode("C major"))
        assertEquals("8A", Harmony.camelotCode("A minor"))
        assertEquals("9B", Harmony.camelotCode("G major"))
        assertEquals("7B", Harmony.camelotCode("F major"))
        assertEquals("1B", Harmony.camelotCode("B major"))
        assertEquals("12B", Harmony.camelotCode("E major"))
        assertNull(Harmony.camelotCode(null))
        assertNull(Harmony.camelotCode("invalid"))
    }

    @Test
    fun sortUpcomingHarmonicallyKeepsCurrentFixedAndGroupsCompatibleTracksFirst() {
        val current = song("0", "Current")
        val clash = song("1", "Clash")
        val unanalyzed = song("2", "Unanalyzed")
        val match = song("3", "PerfectMatch")
        val halfTimeMatch = song("4", "HalfTime")

        val meta = mapOf(
            current to TrackMixMeta(124f, "A minor", "8A", null),
            clash to TrackMixMeta(165f, "F# major", "2B", null),
            match to TrackMixMeta(125f, "C major", "8B", null),
            halfTimeMatch to TrackMixMeta(62.5f, "E minor", "9A", null),
            unanalyzed to null
        )

        val sorted = HarmonicQueueSorter.sortUpcomingHarmonically(
            queue = listOf(current, clash, unanalyzed, match, halfTimeMatch),
            currentIndex = 0,
            metaOf = { meta[it] }
        )

        assertEquals("0", sorted[0].id)
        assertEquals("3", sorted[1].id) // 8B @ 125 BPM matches 8A @ 124 BPM
        assertEquals("4", sorted[2].id) // 9A @ 62.5 BPM (double-time 125) matches 8B
        assertEquals("1", sorted[3].id) // Clashing analyzed track
        assertEquals("2", sorted[4].id) // Unanalyzed tail
    }

    private fun song(id: String, title: String) = Song(
        id = id,
        title = title,
        artist = "Artist",
        album = "Album",
        durationMs = 180_000L,
        mediaUri = "content://media/$id",
        artworkUri = null,
        format = AudioFormat.FLAC
    )
}
