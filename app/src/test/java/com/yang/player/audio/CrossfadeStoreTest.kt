package com.yang.player.audio

import android.media.AudioDeviceInfo
import androidx.media3.common.AudioAttributes
import androidx.media3.common.AuxEffectInfo
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.exoplayer.audio.AudioSink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean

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
    fun busKeepsIncomingClockAtZeroAcrossCrossfadeAndPromotion() {
        val fakeOut = FakeAudioSink()
        val bus = YangCrossfadeBus(fakeOut, { 0L })
        val deckA = bus.createDeckSink(DeckRole.SOLO_DRIVER)
        val deckB = bus.createDeckSink(DeckRole.STANDBY)
        val fmt = pcm16Stereo(48_000)

        val basePts = 1_000_000_000_000L
        deckA.configure(fmt, 0, null)
        deckA.play()
        // Deck A is already at 200 seconds into Song A.
        assertTrue(deckA.handleBuffer(pcm16Buffer(4800, 1000), basePts + 200_000_000L, 1))
        assertEquals(basePts + 200_100_000L, deckA.getCurrentPositionUs(false))

        // Deck B is prepared at 0s (same renderer offset) and held in STANDBY.
        deckB.configure(fmt, 0, null)
        assertFalse(deckB.handleBuffer(pcm16Buffer(4800, 5000), basePts, 1))
        assertEquals(AudioSink.CURRENT_POSITION_NOT_SET, deckB.getCurrentPositionUs(false))

        // Begin crossfade: Deck B feeds 100ms, Deck A mixes 100ms -> Deck B heard pos ~100ms.
        bus.beginCrossfade(deckA, deckB)
        bus.updateGains(0.5f, 0.5f)
        deckB.play()
        assertTrue(deckB.handleBuffer(pcm16Buffer(4800, 5000), basePts, 1))
        assertTrue(bus.incomingHasAudio)
        assertTrue(deckA.handleBuffer(pcm16Buffer(4800, 1000), basePts + 200_100_000L, 1))

        val posDuringFade = deckB.getCurrentPositionUs(false)
        assertTrue("Expected Deck B pos near basePts+100ms, got ${posDuringFade - basePts}",
            (posDuringFade - basePts) in 95_000L..105_000L)

        // Promote Deck B to SOLO_DRIVER: Deck B clock MUST stay continuous (~100ms), NEVER jump to 200s!
        bus.promoteIncomingToSolo(deckB, deckA, forceFullGain = true)
        assertEquals(0, fakeOut.flushCount)
        assertTrue(deckB.handleBuffer(pcm16Buffer(4800, 5000), basePts + 100_000L, 1))
        val posAfterPromote = deckB.getCurrentPositionUs(false)
        assertTrue("Expected Deck B pos near basePts+200ms after promote, got ${posAfterPromote - basePts}",
            (posAfterPromote - basePts) in 195_000L..205_000L)
    }

    @Test
    fun busDrainsIncomingRingTailSeamlesslyOnPromotion() {
        val fakeOut = FakeAudioSink()
        val bus = YangCrossfadeBus(fakeOut, { 0L })
        val deckA = bus.createDeckSink(DeckRole.SOLO_DRIVER)
        val deckB = bus.createDeckSink(DeckRole.STANDBY)
        val fmt = pcm16Stereo(48_000)

        deckA.configure(fmt, 0, null)
        deckA.play()
        assertTrue(deckA.handleBuffer(pcm16Buffer(480, 1000), 0L, 1))
        val framesBeforeFade = fakeOut.writtenFrames

        deckB.configure(fmt, 0, null)
        bus.beginCrossfade(deckA, deckB)
        bus.updateGains(0f, 1f)
        deckB.play()

        // Queue 100ms (4800 frames) into incomingRing without Deck A pulling them.
        assertTrue(deckB.handleBuffer(pcm16Buffer(4800, 7000), 0L, 1))
        assertEquals(4800, bus.incomingBufferedFrames())

        bus.promoteIncomingToSolo(deckB, deckA, forceFullGain = true)
        assertEquals(0, bus.incomingBufferedFrames())
        assertTrue(deckB.hasPendingData())

        // Sending next 10ms (480 frames) MUST drain the 4800-frame ring tail first -> 5280 total new frames.
        assertTrue(deckB.handleBuffer(pcm16Buffer(480, 9000), 100_000L, 1))
        assertEquals(framesBeforeFade + 4800 + 480, fakeOut.writtenFrames)
    }

    @Test
    fun busHandlesOutgoingEarlyEosWithoutEndingSharedOutput() {
        val fakeOut = FakeAudioSink()
        val bus = YangCrossfadeBus(fakeOut, { 0L })
        val outgoingEnded = AtomicBoolean(false)
        bus.onOutgoingEnded = { outgoingEnded.set(true) }

        val deckA = bus.createDeckSink(DeckRole.SOLO_DRIVER)
        val deckB = bus.createDeckSink(DeckRole.STANDBY)
        val fmt = pcm16Stereo(48_000)

        deckA.configure(fmt, 0, null)
        deckA.play()
        deckB.configure(fmt, 0, null)

        bus.beginCrossfade(deckA, deckB)
        deckA.playToEndOfStream()

        assertTrue(outgoingEnded.get())
        assertTrue(bus.outgoingEndedDuringFade)
        assertEquals(0, fakeOut.eosCount)
    }

    @Test
    fun busReconfiguresSharedOutputCleanlyOnSampleRateChangeHandoff() {
        val fakeOut = FakeAudioSink()
        val bus = YangCrossfadeBus(fakeOut, { 0L })
        val deckA = bus.createDeckSink(DeckRole.SOLO_DRIVER)
        val deckB = bus.createDeckSink(DeckRole.STANDBY)
        val fmt44 = pcm16Stereo(44_100)
        val fmt48 = pcm16Stereo(48_000)

        val basePts = 1_000_000_000_000L
        deckA.configure(fmt44, 0, null)
        deckA.play()
        assertTrue(deckA.handleBuffer(pcm16Buffer(4410, 2000), basePts + 180_000_000L, 1))
        assertEquals(44_100, fakeOut.lastConfiguredRate)

        deckB.configure(fmt48, 0, null)
        // Configuring STANDBY must NOT flush or reconfigure sharedOutput.
        assertEquals(44_100, fakeOut.lastConfiguredRate)
        assertEquals(0, fakeOut.flushCount)

        bus.beginCrossfade(deckA, deckB)
        deckB.play()
        assertTrue(deckB.handleBuffer(pcm16Buffer(4800, 3000), basePts, 1)) // 100ms @ 48kHz

        bus.promoteIncomingToSolo(deckB, deckA, forceFullGain = true)
        assertEquals(1, fakeOut.flushCount)
        assertEquals(48_000, fakeOut.lastConfiguredRate)
        assertTrue(deckB.handleBuffer(pcm16Buffer(4800, 3000), basePts + 100_000L, 1))

        val posUs = deckB.getCurrentPositionUs(false)
        assertTrue("Expected Deck B pos near basePts+200ms after 44.1->48 handoff, got ${posUs - basePts}",
            (posUs - basePts) in 195_000L..205_000L)
    }

    @Test
    fun busSoloDriverPassesFullScaleAudioAtStartupAndAfterAbort() {
        val fakeOut = FakeAudioSink()
        val bus = YangCrossfadeBus(fakeOut, { 0L })
        val deckA = bus.createDeckSink(DeckRole.SOLO_DRIVER)
        val deckB = bus.createDeckSink(DeckRole.STANDBY)
        val fmt = pcm16Stereo(48_000)

        deckA.configure(fmt, 0, null)
        deckA.play()
        assertFalse(bus.needsSoloGainRamp())
        assertTrue(deckA.handleBuffer(pcm16Buffer(480, 16000), 0L, 1))
        assertEquals(16000.toShort(), fakeOut.lastSample)

        // Start a crossfade and abort back to deckA -> deckA must stay at full gain (1f).
        deckB.configure(fmt, 0, null)
        bus.beginCrossfade(deckA, deckB)
        bus.abortToOutgoingSolo(deckA, deckB)
        assertFalse(bus.needsSoloGainRamp())
        assertTrue(deckA.handleBuffer(pcm16Buffer(480, 16000), 10_000L, 1))
        assertEquals(16000.toShort(), fakeOut.lastSample)
    }

    private fun pcm16Stereo(sampleRate: Int): Format = Format.Builder()
        .setSampleMimeType(MimeTypes.AUDIO_RAW)
        .setSampleRate(sampleRate)
        .setChannelCount(2)
        .setPcmEncoding(C.ENCODING_PCM_16BIT)
        .build()

    private fun pcm16Buffer(frames: Int, sampleValue: Short): ByteBuffer {
        val buf = ByteBuffer.allocateDirect(frames * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            buf.putShort(sampleValue)
            buf.putShort(sampleValue)
        }
        buf.flip()
        return buf
    }

    private class FakeAudioSink : AudioSink {
        var flushCount = 0
        var eosCount = 0
        var lastConfiguredRate = 0
        var lastFrameBytes = 4
        var writtenFrames = 0L
        var lastSample: Short = 0
        var playing = false
        var ended = false
        private var listener: AudioSink.Listener? = null
        private var attrs = AudioAttributes.DEFAULT
        private var params = PlaybackParameters.DEFAULT

        override fun setListener(listener: AudioSink.Listener) { this.listener = listener }
        override fun supportsFormat(format: Format): Boolean = format.sampleMimeType == MimeTypes.AUDIO_RAW
        override fun getFormatSupport(format: Format): Int = AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
        override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
            lastConfiguredRate = inputFormat.sampleRate
            lastFrameBytes = (inputFormat.channelCount * YangCrossfadeMixer.sampleBytes(inputFormat.pcmEncoding)).coerceAtLeast(1)
            ended = false
        }
        override fun play() { playing = true }
        override fun pause() { playing = false }
        override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
            val frames = buffer.remaining() / lastFrameBytes
            if (frames > 0 && lastFrameBytes >= 2) {
                lastSample = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN).getShort(buffer.position())
            }
            writtenFrames += frames
            buffer.position(buffer.position() + frames * lastFrameBytes)
            return true
        }
        override fun playToEndOfStream() {
            eosCount++
            ended = true
        }
        override fun isEnded(): Boolean = ended
        override fun hasPendingData(): Boolean = false
        override fun getCurrentPositionUs(sourceEnded: Boolean): Long = AudioSink.CURRENT_POSITION_NOT_SET
        override fun handleDiscontinuity() { }
        override fun setPlaybackParameters(playbackParameters: PlaybackParameters) { params = playbackParameters }
        override fun getPlaybackParameters(): PlaybackParameters = params
        override fun setSkipSilenceEnabled(skipSilenceEnabled: Boolean) { }
        override fun getSkipSilenceEnabled(): Boolean = false
        override fun setAudioAttributes(audioAttributes: AudioAttributes) { attrs = audioAttributes }
        override fun getAudioAttributes(): AudioAttributes = attrs
        override fun setAudioSessionId(audioSessionId: Int) { }
        override fun setAuxEffectInfo(auxEffectInfo: AuxEffectInfo) { }
        override fun setPreferredDevice(audioDeviceInfo: AudioDeviceInfo?) { }
        override fun enableTunnelingV21() { }
        override fun disableTunneling() { }
        override fun setVolume(volume: Float) { }
        override fun flush() {
            flushCount++
            ended = false
        }
        override fun reset() { flush() }
        override fun release() { reset() }
    }
}
