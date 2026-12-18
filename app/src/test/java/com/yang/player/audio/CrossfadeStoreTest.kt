package com.yang.player.audio

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class CrossfadeStoreTest {
    @Test
    fun silkBlendPreservesEqualPowerAcrossEntireFade() {
        val points = listOf(0f, 0.25f, 0.5f, 0.75f, 1f)
        for (p in points) {
            val (outGain, inGain) = CrossfadeStore.computeGains(p, CrossfadeCurve.SILK_BLEND)
            val power = outGain * outGain + inGain * inGain
            assertEquals("Equal power violated at p=$p", 1.0, power.toDouble(), 1e-4)
        }
        val (outStart, inStart) = CrossfadeStore.computeGains(0f, CrossfadeCurve.SILK_BLEND)
        assertEquals(1f, outStart, 1e-5f)
        assertEquals(0f, inStart, 1e-5f)

        val (outEnd, inEnd) = CrossfadeStore.computeGains(1f, CrossfadeCurve.SILK_BLEND)
        assertEquals(0f, outEnd, 1e-5f)
        assertEquals(1f, inEnd, 1e-5f)
    }

    @Test
    fun linearCurveFollowsExpectedEndpointsAndMidpoint() {
        val (outMid, inMid) = CrossfadeStore.computeGains(0.5f, CrossfadeCurve.LINEAR)
        assertEquals(0.5f, outMid, 1e-5f)
        assertEquals(0.5f, inMid, 1e-5f)

        val (outEnd, inEnd) = CrossfadeStore.computeGains(1.5f, CrossfadeCurve.LINEAR)
        assertEquals(0f, outEnd, 1e-5f)
        assertEquals(1f, inEnd, 1e-5f)
    }

    @Test
    fun effectiveDurationGuardsShortTracks() {
        assertEquals(0L, CrossfadeStore.effectiveDurationMs(6_000L, 9_500L))
        assertEquals(6_000L, CrossfadeStore.effectiveDurationMs(10_000L, 18_000L))
        assertEquals(6_000L, CrossfadeStore.effectiveDurationMs(6_000L, 200_000L))
        assertEquals(1_500L, CrossfadeStore.effectiveDurationMs(1_200L, 20_000L))
    }

    @Test
    fun sharedPcmMixerCombines16BitStereoWithoutClippingAndResamplesCleanly() {
        val mixer = YangCrossfadeMixer()
        val outSamples = pcm16Buffer(frames = 441, sampleValue = 16384) // +0.5 amplitude @ 44.1 kHz
        assertTrue(mixer.offerOutgoingPcm(outSamples, 44100, 2, C.ENCODING_PCM_16BIT))

        mixer.beginCrossfade()
        mixer.updateGains(outgoingGain = 0.5f, incomingGain = 0.5f)

        val inSamples = pcm16Buffer(frames = 240, sampleValue = 16384) // +0.5 amplitude @ 48 kHz
        val mixedOut = ByteBuffer.allocateDirect(240 * 4).order(ByteOrder.LITTLE_ENDIAN)
        val produced = mixer.mixIntoPcm(inSamples, mixedOut, 48000, 2, C.ENCODING_PCM_16BIT)

        assertEquals(240, produced)
        assertEquals(0, inSamples.remaining())
        // 0.5 * 0.5 + 0.5 * 0.5 = 0.5 -> ~16383
        val sampleL = mixedOut.getShort().toInt()
        val sampleR = mixedOut.getShort().toInt()
        assertTrue("Expected mixed left ~16383, got $sampleL", sampleL in 16200..16500)
        assertTrue("Expected mixed right ~16383, got $sampleR", sampleR in 16200..16500)
    }

    @Test
    fun captureSinkDiscardsPrerollAndTrimsExactTargetSample() {
        val mixer = YangCrossfadeMixer()
        val sink = CaptureAudioSink(mixer)
        mixer.captureTargetUs = 200_000L // 200 ms target
        val format = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setSampleRate(48000)
            .setChannelCount(2)
            .setPcmEncoding(C.ENCODING_PCM_16BIT)
            .build()
        sink.configure(format, 0, null)

        // Buffer 1: 0..100ms -> completely before target, discarded
        val buf1 = pcm16Buffer(frames = 4800, sampleValue = 1000)
        assertTrue(sink.handleBuffer(buf1, 0L, 1))
        assertEquals(0L, mixer.bufferedMs())

        // Buffer 2: 150..250ms -> first 50ms discarded, last 50ms kept
        val buf2 = pcm16Buffer(frames = 4800, sampleValue = 5000)
        assertTrue(sink.handleBuffer(buf2, 150_000L, 1))
        assertEquals(50L, mixer.bufferedMs())
        assertEquals(C.TIME_UNSET, mixer.captureTargetUs)

        // Discard 20ms overshoot from ring head -> 30ms left
        mixer.discardOutgoingMs(20L)
        assertEquals(30L, mixer.bufferedMs())
    }

    private fun pcm16Buffer(frames: Int, sampleValue: Short): ByteBuffer {
        val buf = ByteBuffer.allocateDirect(frames * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            buf.putShort(sampleValue)
            buf.putShort(sampleValue)
        }
        buf.flip()
        return buf
    }
}
