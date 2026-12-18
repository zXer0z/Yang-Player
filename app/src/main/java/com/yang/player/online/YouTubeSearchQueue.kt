package com.yang.player.online

import com.yang.player.model.Song
import java.text.Normalizer
import java.util.Locale

internal object YouTubeSearchQueue {
    private val marks = Regex("\\p{M}+")
    private val punctuation = Regex("[^\\p{L}\\p{N}]+")
    private val separator = Regex("\\s+[-–—|:]\\s+")
    private val brackets = Regex("""\(([^()]*)\)|\[([^\[\]]*)\]""")
    private val uploaderSuffix = Regex("""(?:\s*-\s*topic|\s+(?:official|oficial)|vevo)$""", RegexOption.IGNORE_CASE)
    private val decoration = Regex(
        listOf(
            """(?:official|oficial)(?: (?:music )?(?:video(?: ?clip)?|audio))?""",
            """(?:music )?(?:video(?: ?clip)?|audio)(?: (?:official|oficial|musical))?""",
            """visuali[sz]er|(?:video )?lyric(?:s)?(?: video)?|letras?|subtitulado|4k|hd|hq""",
            """(?:acoustic )?cover(?: by .+)?|karaoke(?: with lyrics)?|instrumental""",
            """(?:.+ )?remix|remaster(?:ed|izado)?(?: \d{4})?|acoustic|acustic[oa]|(?:.+ )?version(?: .+)?""",
            """(?:sesion )?en vivo(?: .+)?|(?:acoustic )?live(?: session| (?:at|from|in|en) .+)?""",
            """(?:radio|extended) (?:edit|mix)|sped up|slowed(?: and reverb| reverb)?"""
        ).joinToString("|", prefix = "(?:", postfix = ")(?: (?:4k|hd|hq))?")
    )
    private val plainSuffix = Regex(
        listOf(
            """(?:official|oficial) (?:music )?(?:video(?: ?clip)?|audio)|(?:video(?: ?clip)?|audio) (?:official|oficial|musical)""",
            """music video|(?:lyric|lyrics) video|lyrics|letras|visuali[sz]er""",
            """cover(?: by .+)?|karaoke(?: with lyrics)?|instrumental|remix|acoustic version|version acustica""",
            """en vivo(?: .+)?|live (?:session|(?:at|from|in|en) .+)""",
            """sped up|slowed(?: (?:[+&] |and |y )?reverb)?|(?:feat\.?|ft\.?|featuring)\s+.+"""
        ).joinToString("|", prefix = """\s+(?:""", postfix = ")(?: (?:4k|hd|hq))?$")
    )

    fun select(seed: Song, candidates: List<Song>): List<Song> {
        val seedArtist = words(artist(seed))
        val names = mutableSetOf(titleKey(seed, seedArtist))
        val ids = mutableSetOf(seed.mediaUri)
        val filtered = candidates.asSequence()
            .filter { it.isOnline && it.mediaUri !in ids }
            .filter { seed.durationMs !in 1L..600_000L || it.durationMs <= 720_000L }
            .filter { seed.durationMs in 1L..30_000L || it.durationMs == 0L || it.durationMs >= 30_000L }
            .filter { candidate ->
                val title = titleKey(candidate, seedArtist)
                title.isNotEmpty() && names.add(title) && ids.add(candidate.mediaUri)
            }
            .take(24)
            .toList()
        return paceArtists(filtered).take(18)
    }

    /** Prevents more than 2 consecutive tracks from the same artist when other artists are present. */
    private fun paceArtists(tracks: List<Song>): List<Song> {
        if (tracks.size < 3) return tracks
        val distinctArtists = tracks.map { words(artist(it)) }.filter { it.isNotEmpty() }.toSet()
        if (distinctArtists.size < 2) return tracks

        val remaining = tracks.toMutableList()
        val paced = ArrayList<Song>(tracks.size)
        var lastArtist = ""
        var runCount = 0

        while (remaining.isNotEmpty()) {
            val pickIndex = if (runCount >= 2 && lastArtist.isNotEmpty()) {
                val alternate = remaining.indexOfFirst {
                    val a = words(artist(it))
                    a.isNotEmpty() && a != lastArtist
                }
                if (alternate >= 0) alternate else 0
            } else {
                0
            }
            val next = remaining.removeAt(pickIndex)
            val artistKey = words(artist(next))
            if (artistKey.isNotEmpty() && artistKey == lastArtist) {
                runCount++
            } else {
                lastArtist = artistKey
                runCount = if (artistKey.isEmpty()) 0 else 1
            }
            paced.add(next)
        }
        return paced
    }

    fun artist(song: Song): String = uploaderSuffix.replace(song.artist.trim(), "").trim()

    fun versionGroups(songs: List<Song>): List<List<Song>> =
        songs.groupBy { titleKey(it, words(artist(it))).ifEmpty { it.id } }.values.toList()

    private fun titleKey(song: Song, seedArtist: String): String {
        val uploader = words(artist(song))
        val withoutDecorations = brackets.replace(fold(song.title)) { match ->
            val label = words(match.groupValues[1].ifEmpty { match.groupValues[2] })
            if (decoration.matches(label)) " " else match.value
        }.trim()
        val parts = separator.split(withoutDecorations).toMutableList()
        while (parts.size > 1 && decoration.matches(words(parts.last()))) {
            val first = words(parts.first())
            if (parts.size == 2 && first.isNotEmpty() && (first == uploader || first == seedArtist)) break
            parts.removeAt(parts.lastIndex)
        }
        val last = words(parts.last())
        val title = when {
            parts.size == 1 -> parts.single()
            last.isNotEmpty() && (last == uploader || last == seedArtist) -> parts.dropLast(1).joinToString(" ")
            else -> parts.drop(1).joinToString(" ")
        }
        val cleaned = plainSuffix.replace(title.trim(), "")
        return words(cleaned).ifEmpty { words(song.title) }
    }

    private fun fold(value: String): String =
        marks.replace(Normalizer.normalize(value, Normalizer.Form.NFKD), "").lowercase(Locale.ROOT)

    private fun words(value: String): String = punctuation.replace(fold(value), " ").trim()
}
