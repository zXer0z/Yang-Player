package com.yang.player.data

import java.text.Normalizer
import java.util.Locale

/** Lookup identity only: never strip version information from the displayed title. */
internal object YouTubeIdentity {
    private val version = Regex("\\b(remix|mix|cover|karaoke|instrumental|live|directo|vivo|acoustic|acustic[oa]|version|edit|remaster(?:ed|izado)?|demo|unplugged|extended|rework|8d|slowed|sped|nightcore|reverb|mashup|bootleg|session|sesion)\\b")
    private val decoration = Regex("(?i)\\s*[\\[(](?:official|oficial|audio|video|music video|official music video|official video|official audio|video oficial|audio oficial|lyrics?|letras?|hd|hq|4k)[\\])]\\s*")
    fun key(value: String): String = Normalizer.normalize(value, Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "").lowercase(Locale.ROOT)
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    fun original(title: String, uploader: String): Pair<String, String>? {
        if (version.containsMatchIn(key(title))) return null
        var clean = decoration.replace(title, " ").trim()
        clean = clean.replace(Regex("(?i)\\s*[-–—|]?\\s+(?:official music video|official video|official audio|video oficial|audio oficial|lyrics|letras|hd|hq|4k)$"), "").trim()
        var artist = uploader.replace(Regex("(?i)(?:\\s*-\\s*topic|\\s+(?:official|oficial)|vevo)$"), "").trim()
        val parts = clean.split(Regex("\\s+[-–—]\\s+"), limit = 2)
        if (parts.size == 2) { artist = parts[0].trim(); clean = parts[1].trim() }
        if (key(clean).isBlank() || key(artist).isBlank()) return null
        return clean to artist
    }
}
