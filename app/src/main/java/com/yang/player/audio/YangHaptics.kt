// Adapted from Mochy-Music (GPL-3.0)
package com.yang.player.audio

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.pow
import kotlin.math.sqrt

enum class HapticFocus(val label: String) {
    BASS("Graves"),
    SUB_BASS("Sub-graves"),
    BEAT("Pulso"),
    FULL("Completo");

    companion object {
        fun fromName(raw: String?): HapticFocus = entries.firstOrNull { it.name == raw } ?: BASS
    }
}

enum class HapticSensitivity(val label: String, val maxRms: Double) {
    SUBTLE("Sutil", 0.65),
    MEDIUM("Media", 0.38),
    STRONG("Fuerte", 0.20);

    companion object {
        fun fromName(raw: String?): HapticSensitivity = entries.firstOrNull { it.name == raw } ?: MEDIUM
    }
}

data class HapticConfig(
    val enabled: Boolean = false,
    val focus: HapticFocus = HapticFocus.BASS,
    val sensitivity: HapticSensitivity = HapticSensitivity.MEDIUM
)

class HapticStore private constructor(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("yang_haptics_v1", Context.MODE_PRIVATE)
    private val _config = MutableStateFlow(load())
    val config = _config.asStateFlow()

    fun current(): HapticConfig = _config.value

    @Synchronized
    fun save(updated: HapticConfig) {
        _config.value = updated
        prefs.edit()
            .putBoolean(KEY_ENABLED, updated.enabled)
            .putString(KEY_FOCUS, updated.focus.name)
            .putString(KEY_SENSITIVITY, updated.sensitivity.name)
            .apply()
    }

    private fun load(): HapticConfig = HapticConfig(
        enabled = prefs.getBoolean(KEY_ENABLED, false),
        focus = HapticFocus.fromName(prefs.getString(KEY_FOCUS, HapticFocus.BASS.name)),
        sensitivity = HapticSensitivity.fromName(prefs.getString(KEY_SENSITIVITY, HapticSensitivity.MEDIUM.name))
    )

    companion object {
        private const val KEY_ENABLED = "enabled"
        private const val KEY_FOCUS = "focus"
        private const val KEY_SENSITIVITY = "sensitivity"

        @Volatile private var instance: HapticStore? = null

        fun get(context: Context): HapticStore =
            instance ?: synchronized(this) {
                instance ?: HapticStore(context.applicationContext).also { instance = it }
            }
    }
}

/** Lightweight zero-allocation PCM-to-vibration engine driven directly by the shared audio bus. */
@UnstableApi
class YangHapticEngine(context: Context) {
    private val appContext = context.applicationContext
    private val store = HapticStore.get(appContext)
    private val vibrator: Vibrator? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            appContext.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            appContext.getSystemService(Vibrator::class.java)
        }
    }.getOrNull()

    private var smoothedAmplitude = 0f
    private var lastVibrateMs = 0L
    private var lastKickMs = 0L
    private var shortTermRms = 0.0
    private var longTermRms = 0.0
    private var filter1 = 0.0
    private var filter2 = 0.0

    fun hasVibrator(): Boolean = vibrator?.hasVibrator() == true

    fun inspect(buffer: ByteBuffer, channels: Int, pcmEncoding: Int) {
        val cfg = store.current()
        if (!cfg.enabled) return
        val vib = vibrator ?: return
        if (!vib.hasVibrator() || channels <= 0 || !buffer.hasRemaining()) return
        val bps = YangCrossfadeMixer.sampleBytes(pcmEncoding)
        val frameBytes = channels * bps
        if (frameBytes <= 0) return
        val frames = buffer.remaining() / frameBytes
        if (frames <= 0) return

        val dup = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        var sumSq = 0.0
        var count = 0
        val stride = if (frames > 512) 4 else 1
        var f = 0
        while (f < frames) {
            var mono = 0.0
            for (ch in 0 until channels) {
                mono += YangCrossfadeMixer.readSample(dup, pcmEncoding).toDouble()
            }
            mono /= channels
            val filtered = when (cfg.focus) {
                HapticFocus.FULL -> mono
                HapticFocus.SUB_BASS -> {
                    filter1 += 0.018 * (mono - filter1)
                    filter1
                }
                HapticFocus.BASS -> {
                    filter1 += 0.042 * (mono - filter1)
                    filter1
                }
                HapticFocus.BEAT -> {
                    filter1 += 0.14 * (mono - filter1)
                    val hp = filter1 - filter2
                    filter2 += 0.012 * (filter1 - filter2)
                    hp
                }
            }
            sumSq += filtered * filtered
            count++
            if (stride > 1) {
                val skipBytes = (stride - 1) * frameBytes
                if (dup.remaining() >= skipBytes) dup.position(dup.position() + skipBytes) else break
            }
            f += stride
        }
        if (count <= 0) return

        val rms = sqrt(sumSq / count)
        val rawIntensity = (rms / cfg.sensitivity.maxRms).coerceIn(0.0, 1.0).pow(1.4).toFloat()
        val gated = if (rawIntensity < 0.04f) 0f else rawIntensity
        val targetAmp = gated * 255f
        val smooth = if (targetAmp > smoothedAmplitude) 0.42f else 0.62f
        smoothedAmplitude = smoothedAmplitude * smooth + targetAmp * (1f - smooth)
        val finalAmp = smoothedAmplitude.toInt().coerceIn(0, 255)

        shortTermRms = shortTermRms * 0.6 + rms * 0.4
        longTermRms = longTermRms * 0.98 + rms * 0.02
        val now = System.currentTimeMillis()
        var isKick = false
        if (shortTermRms > longTermRms * 1.6 && shortTermRms > 0.05 && now - lastKickMs > 150L) {
            isKick = true
            lastKickMs = now
        }

        if (now - lastVibrateMs >= 32L) {
            lastVibrateMs = now
            val (durationMs, amp) = when {
                isKick -> 24L to finalAmp.coerceAtLeast(155)
                finalAmp > 45 -> 18L to (finalAmp / 3).coerceAtLeast(24)
                else -> return
            }
            runCatching {
                vib.vibrate(VibrationEffect.createOneShot(durationMs, amp.coerceIn(1, 255)))
            }
        }
    }
}
