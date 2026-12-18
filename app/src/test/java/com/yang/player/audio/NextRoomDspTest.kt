package com.yang.player.audio

import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

class NextRoomDspTest {
    @Test
    fun attenuatesHighFrequenciesWhilePreservingWarmBass() {
        val processor = NextRoomProcessor()
        val sr = 48000
        val frames = 9600 // 200 ms warmup + measure steady state on last half

        val bass = sineStereo(frames, sr, freqHz = 100.0, amp = 0.5f)
        processor.processStereoFloat(bass, frames, sr, intensity = 0.65f)
        val bassRms = rmsLastHalf(bass, frames)

        val trebleProc = NextRoomProcessor()
        val treble = sineStereo(frames, sr, freqHz = 6000.0, amp = 0.5f)
        trebleProc.processStereoFloat(treble, frames, sr, intensity = 0.65f)
        val trebleRms = rmsLastHalf(treble, frames)

        assertTrue("Expected warm bass to survive muffled filter, got bassRms=$bassRms", bassRms > 0.25f)
        assertTrue(
            "Expected 6 kHz treble heavily muffled vs 100 Hz bass (bass=$bassRms, treble=$trebleRms)",
            trebleRms < bassRms * 0.08f
        )
    }

    @Test
    fun producesNonZeroHallwayReverbTailAndStaysBounded() {
        val processor = NextRoomProcessor()
        val sr = 48000
        val frames = 12000 // 250 ms
        val impulse = FloatArray(frames * 2)
        impulse[0] = 0.9f
        impulse[1] = 0.9f

        processor.processStereoFloat(impulse, frames, sr, intensity = 0.70f)

        var tailEnergy = 0f
        for (i in 2000 until frames) {
            val l = impulse[i * 2]
            val r = impulse[i * 2 + 1]
            assertTrue("Sample out of bounds or NaN: $l / $r", l.isFinite() && r.isFinite() && abs(l) <= 1f && abs(r) <= 1f)
            tailEnergy += l * l + r * r
        }
        assertTrue("Expected non-zero hallway reverb tail, got $tailEnergy", tailEnergy > 1e-4f)
    }

    private fun sineStereo(frames: Int, sr: Int, freqHz: Double, amp: Float): FloatArray {
        val out = FloatArray(frames * 2)
        for (i in 0 until frames) {
            val v = (amp * sin(2.0 * PI * freqHz * i / sr)).toFloat()
            out[i * 2] = v
            out[i * 2 + 1] = v
        }
        return out
    }

    private fun rmsLastHalf(buf: FloatArray, frames: Int): Float {
        val start = frames / 2
        var sumSq = 0.0
        for (i in start until frames) {
            val l = buf[i * 2].toDouble()
            sumSq += l * l
        }
        return sqrt(sumSq / (frames - start)).toFloat()
    }
}
