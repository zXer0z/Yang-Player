package com.yang.player.data

import com.yang.player.model.Song
import org.junit.Assert.assertEquals
import org.junit.Test

class LegacyMixPlaylistsTest {
    private val legacyTrack = song("legacy", "yangmix://track/legacy")
    private val localTrack = song("local", "content://media/external/audio/media/42")
    private val onlineTrack = song("online", "yangyoutube://online")

    @Test
    fun hidesLegacyOnlyListsAndKeepsValidListsEvenWithoutArtwork() {
        val legacy = LocalPlaylist("old", "Lista guardada", listOf(legacyTrack))
        val local = LocalPlaylist("local", "AutoMix", listOf(localTrack))
        val empty = LocalPlaylist("empty", "Lista nueva", emptyList())

        assertEquals(listOf(local, empty), listOf(legacy, local, empty).withoutLegacyMixTracks())
    }

    @Test
    fun keepsPlayableTracksInMixedListsWithoutChangingStoredReferences() {
        val originalTracks = listOf(localTrack, legacyTrack, onlineTrack)
        val mixed = LocalPlaylist("mixed", "Lista mixta", originalTracks)

        assertEquals(
            listOf(mixed.copy(songs = listOf(localTrack, onlineTrack))),
            listOf(mixed).withoutLegacyMixTracks()
        )
        assertEquals(originalTracks, mixed.songs)
    }

    private fun song(id: String, uri: String) =
        Song(id = id, title = id, artist = "", album = "", durationMs = 0, mediaUri = uri)
}
