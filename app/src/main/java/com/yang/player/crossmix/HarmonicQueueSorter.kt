package com.yang.player.crossmix

import com.yang.player.model.Song
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

data class TrackMixMeta(
    val bpm: Float?,
    val key: String?,
    val camelot: String?,
    val vibe: Vibe?
) {
    fun badgeText(): String {
        val parts = mutableListOf<String>()
        if (bpm != null && bpm > 0f) parts.add("${bpm.roundToInt()} BPM")
        if (!camelot.isNullOrBlank()) parts.add(camelot)
        return parts.joinToString(" · ")
    }
}

/**
 * Reorders the upcoming portion of a playback queue into a DJ-friendly
 * harmonic + tempo flow using cached Crossmix BPM/Camelot metadata.
 * Tracks at indices `0..currentIndex` are never moved.
 */
object HarmonicQueueSorter {
    fun sortUpcomingHarmonically(
        queue: List<Song>,
        currentIndex: Int,
        metaOf: (Song) -> TrackMixMeta?
    ): List<Song> {
        if (queue.size <= currentIndex + 2 || currentIndex !in queue.indices) {
            return queue
        }
        val fixed = queue.subList(0, currentIndex + 1)
        val remaining = queue.subList(currentIndex + 1, queue.size).toMutableList()
        val metaCache = HashMap<Song, TrackMixMeta?>(queue.size)
        for (song in queue) {
            metaCache[song] = metaOf(song)
        }

        val result = ArrayList<Song>(queue.size)
        result.addAll(fixed)

        var currentMeta = metaCache[queue[currentIndex]]
        while (remaining.isNotEmpty()) {
            var bestIdx = 0
            var bestCost = Float.POSITIVE_INFINITY
            for (i in remaining.indices) {
                val candidateMeta = metaCache[remaining[i]]
                val cost = transitionCost(currentMeta, candidateMeta)
                if (cost < bestCost) {
                    bestCost = cost
                    bestIdx = i
                }
            }
            val picked = remaining.removeAt(bestIdx)
            result.add(picked)
            val pickedMeta = metaCache[picked]
            if (pickedMeta != null) {
                currentMeta = pickedMeta
            }
        }
        return result
    }

    internal fun transitionCost(from: TrackMixMeta?, to: TrackMixMeta?): Float {
        if (to == null || (to.bpm == null && to.key == null)) {
            return 100f
        }
        val keyCost = if (from?.key != null && to.key != null) {
            when (val dist = Harmony.camelotDistance(from.key, to.key)) {
                0 -> 0f
                1 -> 1.5f
                2 -> 4.0f
                null -> 5.0f
                else -> 8.0f + dist * 2f
            }
        } else {
            5.0f
        }

        val tempoCost = if (from?.bpm != null && from.bpm > 0f && to.bpm != null && to.bpm > 0f) {
            val a = from.bpm
            val b = to.bpm
            val relDiff = min(abs(a - b), min(abs(a - 2f * b), abs(2f * a - b))) / a
            when {
                relDiff <= 0.04f -> 0f
                relDiff <= 0.08f -> 2f
                else -> relDiff * 40f
            }
        } else {
            3.0f
        }
        return keyCost + tempoCost
    }
}
