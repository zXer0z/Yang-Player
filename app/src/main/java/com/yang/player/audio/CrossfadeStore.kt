package com.yang.player.audio

import android.content.Context
import com.yang.player.crossmix.CrossmixLength
import com.yang.player.crossmix.CrossmixSettings
import com.yang.player.crossmix.CrossmixStyle
import com.yang.player.crossmix.CrossmixTempoMatch
import com.yang.player.crossmix.TransportEffect
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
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
    val curve: CrossfadeCurve = CrossfadeCurve.SILK_BLEND,
    val smartMix: Boolean = true,
    /** Selected `CrossmixStyle.name`, or `null` for automatic planner selection. */
    val styleName: String? = null,
    val length: CrossmixLength = CrossmixLength.MEDIUM,
    val tempoMatch: CrossmixTempoMatch = CrossmixTempoMatch.GENTLE,
    val stunts: Boolean = true,
    val respectContinuousAlbums: Boolean = true,
    val transportEffect: TransportEffect = TransportEffect.OFF,
    val transportDurationMs: Int = 900,
) {
    val durationMs: Long get() = durationSec * 1000L

    val selectedStyle: CrossmixStyle?
        get() = styleName?.let { runCatching { CrossmixStyle.valueOf(it) }.getOrNull() }

    fun toCrossmixSettings(): CrossmixSettings = CrossmixSettings(
        length = length,
        tempoMatch = tempoMatch,
        style = selectedStyle,
        stunts = stunts,
        alwaysMix = true,
        stretches = tempoMatch != CrossmixTempoMatch.OFF
    )

    fun valid(): CrossfadeConfig = copy(
        durationSec = durationSec.coerceIn(MIN_DURATION_SEC, MAX_DURATION_SEC),
        styleName = selectedStyle?.name,
        transportDurationMs = transportDurationMs.coerceIn(MIN_TRANSPORT_MS, MAX_TRANSPORT_MS)
    )

    companion object {
        const val MIN_DURATION_SEC = 2
        const val MAX_DURATION_SEC = 12
        const val MIN_TRANSPORT_MS = 400
        const val MAX_TRANSPORT_MS = 2_200
    }
}

/** Persistent settings and equal-power SilkBlend gain curves for track crossfading and Mochy Crossmix. */
class CrossfadeStore private constructor(context: Context) {
    private val preferences = context.applicationContext
        .getSharedPreferences("yang_crossfade_v1", Context.MODE_PRIVATE)
    private val _config = MutableStateFlow(load())
    val config = _config.asStateFlow()

    private val _status = MutableStateFlow("")
    val status = _status.asStateFlow()

    private val _mixingLabel = MutableStateFlow("")
    val mixingLabel = _mixingLabel.asStateFlow()

    private val _testMixRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val testMixRequests = _testMixRequests.asSharedFlow()

    fun current(): CrossfadeConfig = _config.value

    fun setStatus(text: String) {
        _status.value = text
    }

    fun setMixingLabel(text: String) {
        _mixingLabel.value = text
    }

    fun requestTestMix() {
        _testMixRequests.tryEmit(Unit)
    }

    @Synchronized
    fun save(updated: CrossfadeConfig) {
        val clean = updated.valid()
        _config.value = clean
        preferences.edit()
            .putBoolean(KEY_ENABLED, clean.enabled)
            .putInt(KEY_DURATION_SEC, clean.durationSec)
            .putBoolean(KEY_MANUAL_SKIP, clean.manualSkipFade)
            .putString(KEY_CURVE, clean.curve.name)
            .putBoolean(KEY_SMART_MIX, clean.smartMix)
            .putString(KEY_STYLE_NAME, clean.styleName.orEmpty())
            .putString(KEY_LENGTH, clean.length.name)
            .putString(KEY_TEMPO_MATCH, clean.tempoMatch.name)
            .putBoolean(KEY_STUNTS, clean.stunts)
            .putBoolean(KEY_CONTINUOUS_ALBUMS, clean.respectContinuousAlbums)
            .putString(KEY_TRANSPORT_EFFECT, clean.transportEffect.name)
            .putInt(KEY_TRANSPORT_DURATION_MS, clean.transportDurationMs)
            .apply()
    }

    private fun load(): CrossfadeConfig {
        val curveName = preferences.getString(KEY_CURVE, CrossfadeCurve.SILK_BLEND.name)
        val curve = runCatching { CrossfadeCurve.valueOf(curveName.orEmpty()) }
            .getOrDefault(CrossfadeCurve.SILK_BLEND)
        val styleRaw = preferences.getString(KEY_STYLE_NAME, "").orEmpty().ifBlank { null }
        val lengthName = preferences.getString(KEY_LENGTH, CrossmixLength.MEDIUM.name)
        val length = runCatching { CrossmixLength.valueOf(lengthName.orEmpty()) }
            .getOrDefault(CrossmixLength.MEDIUM)
        val tempoName = preferences.getString(KEY_TEMPO_MATCH, CrossmixTempoMatch.GENTLE.name)
        val tempoMatch = runCatching { CrossmixTempoMatch.valueOf(tempoName.orEmpty()) }
            .getOrDefault(CrossmixTempoMatch.GENTLE)
        val transportEffect = TransportEffect.fromName(preferences.getString(KEY_TRANSPORT_EFFECT, TransportEffect.OFF.name))
        return CrossfadeConfig(
            enabled = preferences.getBoolean(KEY_ENABLED, false),
            durationSec = preferences.getInt(KEY_DURATION_SEC, 6),
            manualSkipFade = preferences.getBoolean(KEY_MANUAL_SKIP, true),
            curve = curve,
            smartMix = preferences.getBoolean(KEY_SMART_MIX, true),
            styleName = styleRaw,
            length = length,
            tempoMatch = tempoMatch,
            stunts = preferences.getBoolean(KEY_STUNTS, true),
            respectContinuousAlbums = preferences.getBoolean(KEY_CONTINUOUS_ALBUMS, true),
            transportEffect = transportEffect,
            transportDurationMs = preferences.getInt(KEY_TRANSPORT_DURATION_MS, 900)
        ).valid()
    }

    companion object {
        private const val KEY_ENABLED = "enabled"
        private const val KEY_DURATION_SEC = "duration_sec"
        private const val KEY_MANUAL_SKIP = "manual_skip_fade"
        private const val KEY_CURVE = "curve"
        private const val KEY_SMART_MIX = "smart_mix"
        private const val KEY_STYLE_NAME = "style_name"
        private const val KEY_LENGTH = "length"
        private const val KEY_TEMPO_MATCH = "tempo_match"
        private const val KEY_STUNTS = "stunts"
        private const val KEY_CONTINUOUS_ALBUMS = "respect_continuous_albums"
        private const val KEY_TRANSPORT_EFFECT = "transport_effect"
        private const val KEY_TRANSPORT_DURATION_MS = "transport_duration_ms"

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
