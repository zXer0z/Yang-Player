package com.yang.player.audio

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

enum class CrossfadeCurve(val label: String) {
    SILK_BLEND("SilkBlend"),
    LINEAR("Lineal")
}

data class CrossfadeConfig(
    val enabled: Boolean = false,
    val durationSec: Int = 6,
    val manualSkipFade: Boolean = true,
    val curve: CrossfadeCurve = CrossfadeCurve.SILK_BLEND
) {
    val durationMs: Long get() = durationSec * 1000L

    fun valid(): CrossfadeConfig = copy(
        durationSec = durationSec.coerceIn(MIN_DURATION_SEC, MAX_DURATION_SEC)
    )

    companion object {
        const val MIN_DURATION_SEC = 2
        const val MAX_DURATION_SEC = 12
    }
}

/** Persistent settings and equal-power SilkBlend gain curves for track crossfading. */
class CrossfadeStore private constructor(context: Context) {
    private val preferences = context.applicationContext
        .getSharedPreferences("yang_crossfade_v1", Context.MODE_PRIVATE)
    private val _config = MutableStateFlow(load())
    val config = _config.asStateFlow()

    fun current(): CrossfadeConfig = _config.value

    @Synchronized
    fun save(updated: CrossfadeConfig) {
        val clean = updated.valid()
        _config.value = clean
        preferences.edit()
            .putBoolean(KEY_ENABLED, clean.enabled)
            .putInt(KEY_DURATION_SEC, clean.durationSec)
            .putBoolean(KEY_MANUAL_SKIP, clean.manualSkipFade)
            .putString(KEY_CURVE, clean.curve.name)
            .apply()
    }

    private fun load(): CrossfadeConfig {
        val curveName = preferences.getString(KEY_CURVE, CrossfadeCurve.SILK_BLEND.name)
        val curve = runCatching { CrossfadeCurve.valueOf(curveName.orEmpty()) }
            .getOrDefault(CrossfadeCurve.SILK_BLEND)
        return CrossfadeConfig(
            enabled = preferences.getBoolean(KEY_ENABLED, false),
            durationSec = preferences.getInt(KEY_DURATION_SEC, 6),
            manualSkipFade = preferences.getBoolean(KEY_MANUAL_SKIP, true),
            curve = curve
        ).valid()
    }

    companion object {
        private const val KEY_ENABLED = "enabled"
        private const val KEY_DURATION_SEC = "duration_sec"
        private const val KEY_MANUAL_SKIP = "manual_skip_fade"
        private const val KEY_CURVE = "curve"

        @Volatile private var instance: CrossfadeStore? = null

        fun get(context: Context): CrossfadeStore =
            instance ?: synchronized(this) {
                instance ?: CrossfadeStore(context.applicationContext).also { instance = it }
            }

        /** Returns `(outgoingGain, incomingGain)` for normalized progress in `0f..1f`. */
        fun computeGains(progress: Float, curve: CrossfadeCurve): Pair<Float, Float> {
            val p = progress.coerceIn(0f, 1f)
            return when (curve) {
                CrossfadeCurve.SILK_BLEND -> {
                    val smooth = p * p * (3f - 2f * p)
                    val angle = smooth * (PI / 2.0)
                    cos(angle).toFloat().coerceIn(0f, 1f) to sin(angle).toFloat().coerceIn(0f, 1f)
                }
                CrossfadeCurve.LINEAR -> (1f - p).coerceIn(0f, 1f) to p
            }
        }

        /** Clamps requested crossfade length so short tracks keep their middle section intact. */
        fun effectiveDurationMs(requestedMs: Long, trackDurationMs: Long): Long {
            if (trackDurationMs < 10_000L || requestedMs < 1_000L) return 0L
            return min(requestedMs, trackDurationMs / 3L).coerceAtLeast(1_500L)
        }
    }
}
