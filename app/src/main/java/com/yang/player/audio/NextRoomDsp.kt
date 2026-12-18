package com.yang.player.audio

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tanh

data class NextRoomConfig(
    val enabled: Boolean = false,
    val intensity: Float = 0.65f
) {
    fun valid(): NextRoomConfig = copy(intensity = intensity.coerceIn(MIN_INTENSITY, MAX_INTENSITY))

    companion object {
        const val MIN_INTENSITY = 0.15f
        const val MAX_INTENSITY = 1.0f
    }
}

/** Persistent state for the "Otro cuarto" closed-door acoustic simulator. */
class NextRoomStore private constructor(context: Context) {
    private val preferences = context.applicationContext
        .getSharedPreferences("yang_next_room_v1", Context.MODE_PRIVATE)
    private val _config = MutableStateFlow(load())
    val config = _config.asStateFlow()

    fun current(): NextRoomConfig = _config.value

    @Synchronized
    fun save(updated: NextRoomConfig) {
        val clean = updated.valid()
        _config.value = clean
        preferences.edit()
            .putBoolean(KEY_ENABLED, clean.enabled)
            .putFloat(KEY_INTENSITY, clean.intensity)
            .apply()
    }

    private fun load(): NextRoomConfig = NextRoomConfig(
        enabled = preferences.getBoolean(KEY_ENABLED, false),
        intensity = preferences.getFloat(KEY_INTENSITY, 0.65f)
    ).valid()

    companion object {
        private const val KEY_ENABLED = "enabled"
        private const val KEY_INTENSITY = "intensity"

        @Volatile private var instance: NextRoomStore? = null

        fun get(context: Context): NextRoomStore =
            instance ?: synchronized(this) {
                instance ?: NextRoomStore(context.applicationContext).also { instance = it }
            }
    }
}

/**
 * Pure-JVM real-time stereo DSP simulating music playing behind a closed door / wall:
 * 24 dB/oct Butterworth LPF + 115 Hz wall bass thump + narrowed dry stereo + damped hallway reverb.
 */
class NextRoomProcessor {
    private var configuredRate = 0
    private var lastIntensity = -1f

    // 2 cascaded stereo low-pass biquads (24 dB/oct) + 1 stereo bass resonance peaking biquad
    private val lpf1 = StereoBiquad()
    private val lpf2 = StereoBiquad()
    private val wallBass = StereoBiquad()

    // 4 stereo-decorrelated damped comb filters + 2 series allpass diffusers
    private var combDelaysL = IntArray(4)
    private var combDelaysR = IntArray(4)
    private var combBufL = Array(4) { FloatArray(1) }
    private var combBufR = Array(4) { FloatArray(1) }
    private var combIdxL = IntArray(4)
    private var combIdxR = IntArray(4)
    private var combDampL = FloatArray(4)
    private var combDampR = FloatArray(4)

    private var apDelays = IntArray(2)
    private var apBufL = Array(2) { FloatArray(1) }
    private var apBufR = Array(2) { FloatArray(1) }
    private var apIdx = IntArray(2)

    private var scratchFloat = FloatArray(2048)

    fun reset() {
        lpf1.reset()
        lpf2.reset()
        wallBass.reset()
        for (i in 0 until 4) {
            combBufL[i].fill(0f)
            combBufR[i].fill(0f)
            combIdxL[i] = 0
            combIdxR[i] = 0
            combDampL[i] = 0f
            combDampR[i] = 0f
        }
        for (i in 0 until 2) {
            apBufL[i].fill(0f)
            apBufR[i].fill(0f)
            apIdx[i] = 0
        }
    }

    /** Processes interleaved PCM (`src` -> `dst`, advancing `src` to its limit and flipping `dst`). */
    fun processPcm(
        src: ByteBuffer,
        dst: ByteBuffer,
        sampleRate: Int,
        channels: Int,
        pcmEncoding: Int,
        intensity: Float
    ): Int {
        val bytesPerSample = YangCrossfadeMixer.sampleBytes(pcmEncoding)
        val frameBytes = channels * bytesPerSample
        val frames = if (frameBytes > 0) src.remaining() / frameBytes else 0
        if (frames <= 0) {
            dst.clear()
            dst.limit(0)
            return 0
        }

        val needFloats = frames * 2
        if (scratchFloat.size < needFloats) {
            scratchFloat = FloatArray(max(needFloats, scratchFloat.size * 2))
        }

        val dup = src.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            var l = 0f
            var r = 0f
            for (ch in 0 until channels) {
                val sample = YangCrossfadeMixer.readSample(dup, pcmEncoding)
                if (ch == 0) l = sample
                if (ch == 1) r = sample
            }
            if (channels == 1) r = l
            scratchFloat[i * 2] = l
            scratchFloat[i * 2 + 1] = r
        }

        processStereoFloat(scratchFloat, frames, sampleRate, intensity)

        dst.order(ByteOrder.LITTLE_ENDIAN)
        dst.clear()
        for (i in 0 until frames) {
            val l = scratchFloat[i * 2]
            val r = scratchFloat[i * 2 + 1]
            for (ch in 0 until channels) {
                val out = when (ch) {
                    0 -> l
                    1 -> r
                    else -> 0f
                }
                YangCrossfadeMixer.writeSample(dst, pcmEncoding, out)
            }
        }
        src.position(src.position() + frames * frameBytes)
        dst.flip()
        return frames
    }

    /** Processes `frames` of interleaved stereo floats in place. Safe on pure JVM for unit tests. */
    fun processStereoFloat(interleaved: FloatArray, frames: Int, sampleRate: Int, intensity: Float) {
        if (frames <= 0) return
        val sr = sampleRate.coerceIn(8000, 384000)
        val amount = intensity.coerceIn(NextRoomConfig.MIN_INTENSITY, NextRoomConfig.MAX_INTENSITY)
        ensureSetup(sr, amount)

        val norm = ((amount - NextRoomConfig.MIN_INTENSITY) /
            (NextRoomConfig.MAX_INTENSITY - NextRoomConfig.MIN_INTENSITY)).coerceIn(0f, 1f)

        val stereoWidth = 0.72f - 0.42f * norm
        val dryGain = 0.76f - 0.24f * norm
        val wetGain = 0.20f + 0.30f * norm
        val feedback = 0.72f + 0.12f * norm
        val damp1 = 0.46f + 0.26f * norm
        val damp2 = 1f - damp1
        val outputTrim = 0.88f + 0.14f * norm

        for (i in 0 until frames) {
            val idx = i * 2
            val inL = interleaved[idx]
            val inR = interleaved[idx + 1]

            // Collapse stereo slightly before hitting the wall
            val mid = 0.5f * (inL + inR)
            val side = 0.5f * (inL - inR) * stereoWidth
            var l = mid + side
            var r = mid - side

            // Steep 24 dB/oct low-pass + warm 115 Hz wall resonance
            val s1 = lpf1.step(l, r)
            val s2 = lpf2.step(s1.first, s1.second)
            val bass = wallBass.step(s2.first, s2.second)
            l = bass.first
            r = bass.second

            // Muffled hallway reverb tail (4 damped combs + 2 diffusers)
            val monoIn = 0.5f * (l + r) * 0.24f
            var revL = 0f
            var revR = 0f
            for (c in 0 until 4) {
                val lenL = combDelaysL[c]
                val pL = combIdxL[c]
                val outL = combBufL[c][pL]
                combDampL[c] = outL * damp2 + combDampL[c] * damp1
                combBufL[c][pL] = monoIn + combDampL[c] * feedback
                combIdxL[c] = if (pL + 1 >= lenL) 0 else pL + 1
                revL += outL

                val lenR = combDelaysR[c]
                val pR = combIdxR[c]
                val outR = combBufR[c][pR]
                combDampR[c] = outR * damp2 + combDampR[c] * damp1
                combBufR[c][pR] = monoIn + combDampR[c] * feedback
                combIdxR[c] = if (pR + 1 >= lenR) 0 else pR + 1
                revR += outR
            }

            for (a in 0 until 2) {
                val apLen = apDelays[a]
                val apP = apIdx[a]
                val bufOutL = apBufL[a][apP]
                val bufOutR = apBufR[a][apP]
                val newL = bufOutL - revL
                val newR = bufOutR - revR
                apBufL[a][apP] = revL + bufOutL * 0.5f
                apBufR[a][apP] = revR + bufOutR * 0.5f
                revL = newL
                revR = newR
                apIdx[a] = if (apP + 1 >= apLen) 0 else apP + 1
            }

            val finalL = (l * dryGain + revL * wetGain) * outputTrim
            val finalR = (r * dryGain + revR * wetGain) * outputTrim
            interleaved[idx] = softLimit(finalL)
            interleaved[idx + 1] = softLimit(finalR)
        }
    }

    private fun ensureSetup(sr: Int, intensity: Float) {
        if (sr != configuredRate) {
            configuredRate = sr
            val scale = sr / 44100.0
            val combBase = intArrayOf(1310, 1636, 1812, 1927)
            for (i in 0 until 4) {
                val lLen = max(16, (combBase[i] * scale).toInt())
                val rLen = max(16, ((combBase[i] + 23) * scale).toInt())
                combDelaysL[i] = lLen
                combDelaysR[i] = rLen
                combBufL[i] = FloatArray(lLen)
                combBufR[i] = FloatArray(rLen)
                combIdxL[i] = 0
                combIdxR[i] = 0
                combDampL[i] = 0f
                combDampR[i] = 0f
            }
            val apBase = intArrayOf(225, 76)
            for (i in 0 until 2) {
                val len = max(8, (apBase[i] * scale).toInt())
                apDelays[i] = len
                apBufL[i] = FloatArray(len)
                apBufR[i] = FloatArray(len)
                apIdx[i] = 0
            }
            lpf1.reset()
            lpf2.reset()
            wallBass.reset()
            lastIntensity = -1f
        }
        if (kotlin.math.abs(intensity - lastIntensity) > 0.002f) {
            lastIntensity = intensity
            val norm = ((intensity - NextRoomConfig.MIN_INTENSITY) /
                (NextRoomConfig.MAX_INTENSITY - NextRoomConfig.MIN_INTENSITY)).coerceIn(0f, 1f)
            // Exponential sweep: ~1800 Hz (door ajar) -> ~520 Hz (closed door) -> ~250 Hz (thick wall)
            val cutoffHz = (1800.0 * exp(-1.974 * norm)).coerceIn(220.0, min(2200.0, sr * 0.45))
            lpf1.setLowPass(sr.toDouble(), cutoffHz, 0.5411961)
            lpf2.setLowPass(sr.toDouble(), cutoffHz, 1.3065630)

            val bassGainDb = 1.0 + 2.2 * norm
            wallBass.setPeaking(sr.toDouble(), min(115.0, sr * 0.4), 0.75, bassGainDb)
        }
    }

    private fun softLimit(x: Float): Float {
        if (x > 0.92f || x < -0.92f) {
            return tanh(x.toDouble()).toFloat().coerceIn(-1f, 1f)
        }
        return x
    }

    private class StereoBiquad {
        private var b0 = 1f
        private var b1 = 0f
        private var b2 = 0f
        private var a1 = 0f
        private var a2 = 0f
        private var z1L = 0f
        private var z2L = 0f
        private var z1R = 0f
        private var z2R = 0f

        fun reset() {
            z1L = 0f; z2L = 0f; z1R = 0f; z2R = 0f
        }

        fun setLowPass(sampleRate: Double, freqHz: Double, q: Double) {
            val w0 = 2.0 * PI * freqHz / sampleRate
            val cosW0 = cos(w0)
            val alpha = sin(w0) / (2.0 * q)
            val a0 = 1.0 + alpha
            b0 = (((1.0 - cosW0) * 0.5) / a0).toFloat()
            b1 = ((1.0 - cosW0) / a0).toFloat()
            b2 = b0
            a1 = ((-2.0 * cosW0) / a0).toFloat()
            a2 = ((1.0 - alpha) / a0).toFloat()
        }

        fun setPeaking(sampleRate: Double, freqHz: Double, q: Double, gainDb: Double) {
            val a = 10.0.pow(gainDb / 40.0)
            val w0 = 2.0 * PI * freqHz / sampleRate
            val cosW0 = cos(w0)
            val alpha = sin(w0) / (2.0 * q)
            val a0 = 1.0 + alpha / a
            b0 = ((1.0 + alpha * a) / a0).toFloat()
            b1 = ((-2.0 * cosW0) / a0).toFloat()
            b2 = ((1.0 - alpha * a) / a0).toFloat()
            a1 = ((-2.0 * cosW0) / a0).toFloat()
            a2 = ((1.0 - alpha / a) / a0).toFloat()
        }

        fun step(inL: Float, inR: Float): Pair<Float, Float> {
            val outL = b0 * inL + z1L
            z1L = b1 * inL - a1 * outL + z2L
            z2L = b2 * inL - a2 * outL

            val outR = b0 * inR + z1R
            z1R = b1 * inR - a1 * outR + z2R
            z2R = b2 * inR - a2 * outR
            return outL to outR
        }
    }
}
