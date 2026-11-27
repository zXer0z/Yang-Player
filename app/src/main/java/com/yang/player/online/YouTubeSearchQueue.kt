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
        return candidates.asSequence()
            .filter { it.isOnline && it.mediaUri !in ids }
            .filter { candidate ->
                val title = titleKey(candidate, seedArtist)
                title.isNotEmpty() && names.add(title) && ids.add(candidate.mediaUri)
            }
            .take(12)
            .toList()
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
