package com.yang.player.data

import com.yang.player.model.AudioFormat
import com.yang.player.model.Song
import java.util.Locale

enum class ListeningSource(val label: String) {
    ALL("Todo"),
    LOCAL("Local"),
    NAVIDROME("Navidrome"),
    YOUTUBE("YouTube")
}

data class TrackListeningStats(
    val playCount: Int = 0,
    val listenedMs: Long = 0,
    val lastPlayedAt: Long = 0,
    val resumePositionMs: Long = 0,
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val durationMs: Long = 0,
    val mediaUri: String = "",
    val artworkUri: String = "",
    val source: String = ""
) {
    fun resolvedSource(songId: String, knownSong: Song? = null): ListeningSource {
        when (source.trim().uppercase(Locale.ROOT)) {
            "YOUTUBE" -> return ListeningSource.YOUTUBE
            "NAVIDROME" -> return ListeningSource.NAVIDROME
            "LOCAL" -> return ListeningSource.LOCAL
        }
        return when {
            songId.startsWith("yt:") ||
                mediaUri.startsWith("yangyoutube://") ||
                knownSong?.isOnline == true -> ListeningSource.YOUTUBE
            songId.startsWith(ServerLibrary.SCHEME) ||
                mediaUri.startsWith(ServerLibrary.SCHEME) ||
                knownSong?.mediaUri?.startsWith(ServerLibrary.SCHEME) == true -> ListeningSource.NAVIDROME
            else -> ListeningSource.LOCAL
        }
    }

    fun toSongOrNull(songId: String): Song? {
        if (title.isBlank() || mediaUri.isBlank()) return null
        val src = resolvedSource(songId)
        return Song(
            id = songId,
            title = title,
            artist = artist,
            album = album.ifBlank { if (src == ListeningSource.YOUTUBE) "YouTube" else "" },
            durationMs = durationMs,
            mediaUri = mediaUri,
            artworkUri = artworkUri.ifBlank { null },
            format = if (src == ListeningSource.YOUTUBE) AudioFormat.M4A else AudioFormat.UNKNOWN,
            sampleRateHz = 0,
            bitDepth = 0
        )
    }
}

data class ListeningProfile(
    val tracks: Map<String, TrackListeningStats> = emptyMap(),
    val favoriteIds: Set<String> = emptySet(),
    val hourlyMs: List<Long> = List(24) { 0L },
    val monthlyMs: Map<String, Long> = emptyMap()
)
