// Adapted from Mochy-Music (GPL-3.0)
package com.yang.player.crossmix

/** How long a crossmix overlap may run: scales the planner's overlap caps. */
enum class CrossmixLength(val label: String, val scale: Float) {
    SHORT("Corto", 0.6f),
    MEDIUM("Medio", 1f),
    LONG("Largo", 1.5f),
}

/** How far the incoming song may be sped up/slowed down to meet the outgoing tempo. */
enum class CrossmixTempoMatch(val label: String, val maxSpeedUp: Float) {
    OFF("Off", 0.006f),
    GENTLE("Suave", 0.04f),
    FULL("Completo", 0.08f),
}

/** The listener's choices for how crossmix mixes, read by the planner. */
data class CrossmixSettings(
    val length: CrossmixLength = CrossmixLength.MEDIUM,
    val tempoMatch: CrossmixTempoMatch = CrossmixTempoMatch.GENTLE,
    /** One style for every mix, or null for the one that fits the pair. */
    val style: CrossmixStyle? = null,
    /** Whether backspins, tape stops, risers and the like may be picked when energy jumps. */
    val stunts: Boolean = true,
    /** Every hand-over a real blend of both songs, even without a beat to lock to. */
    val alwaysMix: Boolean = true,
    /** False when tempo stretching is disabled. */
    val stretches: Boolean = true,
) {
    companion object {
        val Default = CrossmixSettings()
    }
}
