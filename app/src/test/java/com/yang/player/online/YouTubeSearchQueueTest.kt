package com.yang.player.online

import com.yang.player.model.Song
import org.junit.Assert.assertEquals
import org.junit.Test

class YouTubeSearchQueueTest {
    @Test
    fun groupsOfficialVideosAndAcousticVersionsWithoutLosingTheOriginalRows() {
        val song = track("1", "Laguna", "Rouss y Leo Rizzi")
        val video = track("2", "Rouss, Leo Rizzi - Laguna (Videoclip Oficial)", "Rouss")
        val acoustic = track("3", "Laguna (Versión Acústica)", "Leo Rizzi")
        val other = track("4", "Puro", "Leo Rizzi")

        assertEquals(listOf(listOf(song, video, acoustic), listOf(other)),
            YouTubeSearchQueue.versionGroups(listOf(song, video, acoustic, other)))
        assertEquals(listOf(other), YouTubeSearchQueue.select(song, listOf(video, acoustic, other)))
    }

    @Test
    fun resumesUnfinishedLongVideosAndFiltersFeedbackOnlyFromRecommendations() {
        val video = track("1", "Episodio", "Un Canal").copy(durationMs = 600_000L)
        val anotherVideo = track("2", "Otro episodio", "UN CANAL")
        val saved = track("3", "Primero para ver", "Otro canal")
        val preferences = YouTubePreferences(watchLater = listOf(saved, video), hiddenTracks = setOf(saved.id), quietChannels = setOf("un canal"))

        assertEquals(listOf(true, false, false),
            listOf(120_000L, 10_000L, 590_000L).map { YouTubeHistoryItem(video, it).resumable })
        assertEquals(emptyList<Song>(), listOf(video, anotherVideo, saved).filter(preferences::allows))
        assertEquals(listOf(saved, video), preferences.watchLater)
    }

    @Test
    fun searchQueueSkipsAlternateUploadsOfTheSeedAndOfRecommendations() {
        val seed = track("1", "Luz de Día", "Los Enanitos Verdes - Topic")
        val next = track("8", "Los Enanitos Verdes - Lamento Boliviano (Video oficial)")
        val other = track("12", "Por el resto")

        val candidates = listOf(
            seed,
            track("2", "Los Enanitos Verdes - Luz de Día (Official Music Video)"),
            track("3", "Luz de Dia - Los Enanitos Verdes [Letra]", "Canal de letras"),
            track("4", "Cantante - Luz de Día (Acoustic Cover)"),
            track("5", "Luz de Día (DJ Remix)"),
            track("6", "Luz de Día slowed + reverb"),
            track("7", "Luz de Día Karaoke with Lyrics"),
            next,
            track("9", "Lamento Boliviano (En Vivo)"),
            track("10", "LAMENTO BOLIVIANO [Lyric Video HD]"),
            next.copy(title = "Otra etiqueta para el mismo video"),
            other
        )

        assertEquals(listOf(next, other), YouTubeSearchQueue.select(seed, candidates))
    }

    @Test
    fun searchQueuePreservesDistinctTitlesAndServiceOrder() {
        val seed = track("1", "Live Forever", "Oasis - Topic")
        val candidates = listOf(
            track("2", "Oasis - Live Forever (Live at Knebworth)", "Oasis"),
            track("3", "Live and Let Die (Official Audio)"),
            track("4", "Forever"),
            track("5", "(What's the Story) Morning Glory?"),
            track("6", "Wonderwall").copy(mediaUri = "file:///music/wonderwall.flac"),
            track("7", "Don't Look Back in Anger")
        )

        assertEquals(listOf("3", "4", "5", "7"), YouTubeSearchQueue.select(seed, candidates).map(Song::id))
    }

    private fun track(id: String, title: String, artist: String = "Canal") =
        Song(id, title, artist, "YouTube", 180_000L, "yangyoutube://watch/$id")
}
