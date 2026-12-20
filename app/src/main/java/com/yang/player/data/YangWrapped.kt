package com.yang.player.data

import com.yang.player.crossmix.TrackMixMeta
import com.yang.player.model.Song
import java.util.Calendar
import java.util.Locale
import kotlin.math.roundToInt

data class WrappedTrack(
    val song: Song,
    val plays: Int,
    val listenedMs: Long
)

data class WrappedArtist(
    val name: String,
    val plays: Long,
    val listenedMs: Long,
    val artworkUri: String?
)

data class YangWrappedSummary(
    val yearLabel: String,
    val totalMs: Long,
    val totalPlays: Long,
    val uniqueTracks: Int,
    val uniqueArtists: Int,
    val favoriteSource: ListeningSource,
    val sourceBreakdown: List<Pair<ListeningSource, Long>>,
    val topArtist: WrappedArtist?,
    val topTrack: WrappedTrack?,
    val topTracks: List<WrappedTrack>,
    val peakHour: Int?,
    val personaTitle: String,
    val personaSubtitle: String,
    val avgBpm: Int?,
    val favoriteVibe: String?
)

fun buildYangWrapped(
    profile: ListeningProfile,
    knownSongs: List<Song>,
    mixMetaOf: (Song) -> TrackMixMeta? = { null },
    year: Int = Calendar.getInstance().get(Calendar.YEAR)
): YangWrappedSummary {
    val byId = knownSongs.associateBy { it.id }
    val active = profile.tracks.entries.filter { it.value.listenedMs > 0L }

    var totalMs = 0L
    var totalPlays = 0L
    val sourceTotals = linkedMapOf(
        ListeningSource.YOUTUBE to 0L,
        ListeningSource.LOCAL to 0L,
        ListeningSource.NAVIDROME to 0L
    )
    val resolvedTracks = mutableListOf<Triple<WrappedTrack, ListeningSource, String>>()
    val artistBuckets = linkedMapOf<String, Triple<String, LongArray, String?>>() // key -> (displayName, [ms, plays], art)

    for ((id, stats) in active) {
        val known = byId[id]
        val src = stats.resolvedSource(id, known)
        totalMs += stats.listenedMs
        totalPlays += stats.playCount.toLong()
        sourceTotals[src] = (sourceTotals[src] ?: 0L) + stats.listenedMs

        val song = known ?: stats.toSongOrNull(id) ?: continue
        resolvedTracks.add(Triple(WrappedTrack(song, stats.playCount, stats.listenedMs), src, id))

        val rawArtist = song.artist.trim()
        if (rawArtist.isNotBlank()) {
            val artistKey = rawArtist.lowercase(Locale.ROOT)
            val prev = artistBuckets[artistKey]
            val art = prev?.third ?: song.artworkUri
            if (prev == null) {
                artistBuckets[artistKey] = Triple(rawArtist, longArrayOf(stats.listenedMs, stats.playCount.toLong()), art)
            } else {
                prev.second[0] += stats.listenedMs
                prev.second[1] += stats.playCount.toLong()
                if (prev.third == null && !song.artworkUri.isNullOrBlank()) {
                    artistBuckets[artistKey] = prev.copy(third = song.artworkUri)
                }
            }
        }
    }

    val topTracks = resolvedTracks
        .map { it.first }
        .sortedWith(
            compareByDescending<WrappedTrack> { it.plays }
                .thenByDescending { it.listenedMs }
        )
        .take(5)

    val topArtist = artistBuckets.values
        .maxByOrNull { it.second[0] }
        ?.let { (name, totals, art) ->
            WrappedArtist(name = name, plays = totals[1], listenedMs = totals[0], artworkUri = art)
        }

    val breakdown = sourceTotals.entries
        .filter { it.value > 0L }
        .sortedByDescending { it.value }
        .map { it.key to it.value }

    val favoriteSource = breakdown.firstOrNull()?.first ?: ListeningSource.LOCAL

    val peakHour = profile.hourlyMs
        .withIndex()
        .filter { it.value > 0L }
        .maxByOrNull { it.value }
        ?.index

    val metas = topTracks.mapNotNull { mixMetaOf(it.song) }
    val avgBpm = metas.mapNotNull { it.bpm?.takeIf { b -> b > 0f } }
        .takeIf { it.isNotEmpty() }
        ?.average()
        ?.roundToInt()

    val favoriteVibe = metas.mapNotNull { it.vibe?.label() }
        .groupingBy { it }
        .eachCount()
        .maxByOrNull { it.value }
        ?.key

    val (personaTitle, personaSubtitle) = when (peakHour) {
        in 22..23, in 0..4 -> "Búho Nocturno" to "Tu mejor música suena cuando la ciudad duerme"
        in 5..11 -> "Madrugador Hi-Fi" to "Arrancas el día con tu playlist al máximo"
        in 12..17 -> "Ritmo de Tarde" to "La música acompaña cada hora de tu tarde"
        in 18..21 -> "Vibra de Atardecer" to "Tus sesiones fuertes llegan al caer el sol"
        else -> when (favoriteSource) {
            ListeningSource.LOCAL -> "Coleccionista Audiófilo" to "Tu biblioteca local manda en cada sesión"
            ListeningSource.NAVIDROME -> "Arquitecto de Nube" to "Tu servidor personal siempre va contigo"
            else -> "Explorador Sin Pausa" to "Descubriendo nuevos sonidos a cada momento"
        }
    }

    return YangWrappedSummary(
        yearLabel = year.toString(),
        totalMs = totalMs,
        totalPlays = totalPlays,
        uniqueTracks = active.size,
        uniqueArtists = artistBuckets.size,
        favoriteSource = favoriteSource,
        sourceBreakdown = breakdown,
        topArtist = topArtist,
        topTrack = topTracks.firstOrNull(),
        topTracks = topTracks,
        peakHour = peakHour,
        personaTitle = personaTitle,
        personaSubtitle = personaSubtitle,
        avgBpm = avgBpm,
        favoriteVibe = favoriteVibe
    )
}

private fun com.yang.player.crossmix.Vibe.label(): String = when {
    energy >= 0.72f && danceability >= 0.58f -> "Energía de Pista"
    energy >= 0.65f -> "Alta Energía"
    bassWeight >= 0.62f -> "Graves Profundos"
    energy <= 0.36f && brightness <= 0.45f -> "Chill Nocturno"
    minor && energy <= 0.52f -> "Melancólico"
    brightness >= 0.62f -> "Luminoso"
    else -> "Equilibrado"
}

internal fun formatWrappedTime(ms: Long): String {
    if (ms in 1L..59_999L) return "<1 min"
    val minutes = ms / 60_000L
    return when {
        minutes < 60L -> "$minutes min"
        else -> "${minutes / 60L} h ${minutes % 60L} min"
    }
}
