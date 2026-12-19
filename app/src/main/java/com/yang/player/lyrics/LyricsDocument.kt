package com.yang.player.lyrics

data class LyricSegment(val startMs: Long, val endMs: Long, val from: Int, val until: Int)
data class LyricLine(val text: String, val startMs: Long? = null, val endMs: Long? = null, val segments: List<LyricSegment> = emptyList())
data class InstrumentalBreak(val startMs: Long, val endMs: Long, val nextLineIndex: Int)
data class LyricsDocument(
    val lines: List<LyricLine>,
    val language: LyricsLanguage? = null,
    val translation: LyricsDocument? = null,
    private val showInstrumentalBreaks: Boolean = true,
    val provider: String = ""
) {
    val synchronized = lines.any { it.startMs != null }
    val enhanced = lines.any { it.segments.isNotEmpty() }
    // Supports explicit cue/word ends as well as plain synced LRC intros (>= 5s)
    // and inter-line gaps (>= 8.5s) where a vocal phrase naturally wraps up.
    val instrumentalBreaks: List<InstrumentalBreak> = buildList {
        if (!showInstrumentalBreaks) return@buildList
        var vocalEnd = 0L
        var hasSeenTimedLine = false
        var prevHadExplicitEnd = false
        lines.forEachIndexed { index, line ->
            val start = line.startMs ?: return@forEachIndexed
            if (!hasSeenTimedLine) {
                if (start >= 5_000L) add(InstrumentalBreak(0L, start, index))
                hasSeenTimedLine = true
            } else if (prevHadExplicitEnd) {
                if (start - vocalEnd >= 5_000L) add(InstrumentalBreak(vocalEnd, start, index))
            } else {
                // Plain synced LRC has no endMs: assume ~3.5s for the previous line when gap >= 8.5s.
                if (start - vocalEnd >= 8_500L) add(InstrumentalBreak(vocalEnd + 3_500L, start, index))
            }
            val wordEnd = line.segments.maxOfOrNull { it.endMs }
            val explicitEnd = if (wordEnd != null) minOf(wordEnd, line.endMs ?: wordEnd) else line.endMs
            prevHadExplicitEnd = explicitEnd != null
            vocalEnd = maxOf(vocalEnd, explicitEnd ?: start, start)
        }
    }

    fun instrumentalBreakAt(positionMs: Long): InstrumentalBreak? = instrumentalBreaks.firstOrNull {
        positionMs >= it.startMs && positionMs < it.endMs
    }
    fun activeIndex(positionMs: Long): Int {
        if (!synchronized) return -1
        var low = 0
        var high = lines.lastIndex
        var result = -1
        while (low <= high) {
            val middle = (low + high) ushr 1
            if ((lines[middle].startMs ?: Long.MAX_VALUE) <= positionMs) {
                result = middle
                low = middle + 1
            } else high = middle - 1
        }
        return result.takeIf { it >= 0 && positionMs < (lines[it].endMs ?: Long.MAX_VALUE) } ?: -1
    }
}
