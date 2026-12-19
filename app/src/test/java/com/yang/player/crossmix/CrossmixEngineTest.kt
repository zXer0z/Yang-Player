package com.yang.player.crossmix

import android.media.AudioDeviceInfo
import androidx.media3.common.AudioAttributes
import androidx.media3.common.AuxEffectInfo
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.exoplayer.audio.AudioSink
import com.yang.player.audio.CrossmixBusScript
import com.yang.player.audio.DeckRole
import com.yang.player.audio.YangCrossfadeBus
import com.yang.player.audio.YangCrossfadeMixer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class CrossmixEngineTest {

    @Test
    fun all27StylesEvaluateFiniteBoundedParams() {
        val outParams = FxParams()
        val inParams = FxParams()
        assertEquals(27, CrossmixStyle.entries.size)

        for (style in CrossmixStyle.entries) {
            for (length in style.lengths) {
                val swap = style.swapAt(length).toFloat()
                val end = (length + style.tailBeats + 1).toFloat()
                var beat = -1f
                while (beat <= end) {
                    style.evaluate(CrossmixRole.Outgoing, beat, length.toFloat(), swap, 0, outParams)
                    style.evaluate(CrossmixRole.Incoming, beat, length.toFloat(), swap, 0, inParams)

                    assertTrue("${style.name} out gain finite", outParams.gain.isFinite() && outParams.gain >= 0f)
                    assertTrue("${style.name} in gain finite", inParams.gain.isFinite() && inParams.gain >= 0f)
                    assertTrue("${style.name} out lowCut finite", outParams.lowCutHz.isFinite())
                    assertTrue("${style.name} out highCut finite", outParams.highCutHz.isFinite())
                    assertTrue("${style.name} in lowCut finite", inParams.lowCutHz.isFinite())
                    assertTrue("${style.name} in highCut finite", inParams.highCutHz.isFinite())
                    val hr = headroom(outParams.gain, inParams.gain)
                    assertTrue("${style.name} headroom bounded", hr.isFinite() && hr in 0f..1f)

                    beat += 0.5f
                }
            }
        }
    }

    @Test
    fun deckDspProcessesAllCoreStylesWithoutNanOrClipping() {
        val sr = 48_000
        val styles = listOf(
            CrossmixStyle.SilkBlend,
            CrossmixStyle.BassSwap,
            CrossmixStyle.FilterSweep,
            CrossmixStyle.EchoOut,
            CrossmixStyle.ReverbWash,
            CrossmixStyle.TapeStop,
            CrossmixStyle.Backspin,
            CrossmixStyle.LoopRoll,
            CrossmixStyle.Dampen,
            CrossmixStyle.SpatialOrbit,
            CrossmixStyle.LofiMelt
        )
        val dsp = CrossmixDeckDsp()
        dsp.ensure(sr)
        val inL = FloatArray(CrossmixDeckDsp.BLOCK_FRAMES)
        val inR = FloatArray(CrossmixDeckDsp.BLOCK_FRAMES)
        val outL = FloatArray(CrossmixDeckDsp.BLOCK_FRAMES)
        val outR = FloatArray(CrossmixDeckDsp.BLOCK_FRAMES)
        val params = FxParams()

        for (style in styles) {
            dsp.clearState()
            val length = style.lengths.first().toFloat()
            val swap = style.swapAt(length.toInt()).toFloat()
            var maxAbs = 0f
            var frame = 0
            // Render 2 seconds across the transition
            val totalFrames = sr * 2
            while (frame < totalFrames) {
                val block = CrossmixDeckDsp.BLOCK_FRAMES
                for (i in 0 until block) {
                    val s = (0.5 * sin(2.0 * PI * 440.0 * (frame + i) / sr)).toFloat()
                    inL[i] = s
                    inR[i] = s
                }
                val beat = (frame.toFloat() / totalFrames.toFloat()) * length
                style.evaluate(CrossmixRole.Outgoing, beat, length, swap, 0, params)
                dsp.processBlock(inL, inR, outL, outR, block, params, beat, 500.0, 500.0)
                for (i in 0 until block) {
                    val l = CrossmixDeckDsp.softLimit(outL[i])
                    val r = CrossmixDeckDsp.softLimit(outR[i])
                    assertTrue("${style.name} L finite", l.isFinite() && l in -1f..1f)
                    assertTrue("${style.name} R finite", r.isFinite() && r in -1f..1f)
                    maxAbs = maxOf(maxAbs, abs(l), abs(r))
                }
                frame += block
            }
            assertTrue("${style.name} produced audible output (max=$maxAbs)", maxAbs > 0.05f)
        }
        dsp.release()
    }

    @Test
    fun busRunsBlendAndDropCrossmixCleanlyWithoutClockJump() {
        val fakeOut = FakeAudioSink()
        val bus = YangCrossfadeBus(fakeOut, { 0L })
        val fmt = pcm16Stereo(48_000)
        val basePts = 500_000_000L

        // 1) Overlapping blend style: BassSwap
        val deckA = bus.createDeckSink(DeckRole.SOLO_DRIVER)
        val deckB = bus.createDeckSink(DeckRole.STANDBY)
        deckA.configure(fmt, 0, null)
        deckA.play()
        assertTrue(deckA.handleBuffer(pcm16Buffer(4800, 8000), basePts + 180_000_000L, 1))
        deckB.configure(fmt, 0, null)

        val blendScript = CrossmixBusScript(
            style = CrossmixStyle.BassSwap,
            lengthBeats = 4f,
            swapBeat = 2f,
            tailBeats = 0,
            beatMs = 200.0, // 800ms total
            inMusicalBeatMs = 200.0
        )
        bus.beginCrossmix(deckA, deckB, blendScript)
        assertTrue(bus.incomingPreWakeNeeded)
        assertTrue(bus.incomingDropReached)
        deckB.play()
        // Feed 960ms of incoming audio in chunks while outgoing pulls 960ms
        for (i in 0 until 12) {
            assertTrue(deckB.handleBuffer(pcm16Buffer(3840, 10000), basePts + i * 80_000L, 1))
            assertTrue(deckA.handleBuffer(pcm16Buffer(3840, 6000), basePts + 180_100_000L + i * 80_000L, 1))
        }
        assertTrue("Expected blend crossmixComplete", bus.crossmixComplete)
        val flushBefore = fakeOut.flushCount
        bus.promoteIncomingToSolo(deckB, deckA, forceFullGain = true)
        assertEquals(flushBefore, fakeOut.flushCount)
        assertTrue(deckB.handleBuffer(pcm16Buffer(4800, 10000), basePts + 960_000L, 1))
        val posAfterBlend = deckB.getCurrentPositionUs(false) - basePts
        assertTrue("Expected Deck B clock ~1s, got ${posAfterBlend}us", posAfterBlend in 900_000L..1_150_000L)

        // 2) Drop style: EchoOut (entersAtEnd = true)
        val deckC = bus.createDeckSink(DeckRole.STANDBY)
        deckC.configure(fmt, 0, null)
        val dropScript = CrossmixBusScript(
            style = CrossmixStyle.EchoOut,
            lengthBeats = 4f,
            swapBeat = 4f,
            tailBeats = 1,
            beatMs = 200.0, // 800ms to drop, 1000ms total
            inMusicalBeatMs = 200.0
        )
        bus.beginCrossmix(deckB, deckC, dropScript)
        assertFalse(bus.incomingPreWakeNeeded)
        assertFalse(bus.incomingDropReached)
        // Outgoing runs 800ms -> should trigger preWake & drop
        for (i in 0 until 10) {
            assertTrue(deckB.handleBuffer(pcm16Buffer(3840, 7000), basePts + 1_060_000L + i * 80_000L, 1))
        }
        assertTrue("Expected incomingPreWakeNeeded before drop", bus.incomingPreWakeNeeded)
        assertTrue("Expected incomingDropReached at drop", bus.incomingDropReached)
        bus.wakeIncomingForDrop(deckC)
        deckC.play()
        assertTrue(deckC.handleBuffer(pcm16Buffer(4800, 12000), basePts, 1))
        for (i in 0 until 4) {
            assertTrue(deckB.handleBuffer(pcm16Buffer(3840, 7000), basePts + 1_860_000L + i * 80_000L, 1))
        }
        assertTrue("Expected drop crossmixComplete", bus.crossmixComplete)
    }

    @Test
    fun plannerFindsBeatMatchedTransitionFromSyntheticAnalysis() {
        val outAnalysis = syntheticTrackAnalysis(bpm = 120f, durationMs = 180_000L)
        val inAnalysis = syntheticTrackAnalysis(bpm = 122f, durationMs = 180_000L)
        val plan = CrossmixPlanner.plan(
            outgoing = CrossmixTrackInput("out", 180_000L, outAnalysis, null),
            incoming = CrossmixTrackInput("in", 180_000L, inAnalysis, null),
            settings = CrossmixSettings(
                length = CrossmixLength.MEDIUM,
                tempoMatch = CrossmixTempoMatch.GENTLE,
                style = CrossmixStyle.BassSwap,
                stunts = true,
                alwaysMix = true,
                stretches = true
            )
        )
        assertEquals(CrossmixStyle.BassSwap, plan.style)
        assertTrue("Expected beat-matched plan", plan.beatMatched)
        assertTrue("Expected valid outStartMs=${plan.outStartMs}", plan.outStartMs in 150_000L..179_000L)
        assertTrue("Expected valid inSpeed=${plan.inSpeed}", plan.inSpeed in 0.96f..1.04f)
        assertEquals(1f, plan.outSpeed, 1e-5f)
    }

    private fun syntheticTrackAnalysis(bpm: Float, durationMs: Long): TrackAnalysis {
        val periodMs = 60_000.0 / bpm
        val beatCount = (durationMs / periodMs).toInt()
        val beatsMs = LongArray(beatCount) { (it * periodMs).toLong() }
        val barBeats = (0 until beatCount step 4).toList().toIntArray()
        val seconds = (durationMs / 1_000L).toInt()
        return TrackAnalysis(
            analyzedMs = durationMs,
            complete = true,
            bpm = bpm,
            bpmConfidence = 0.92f,
            beatsMs = beatsMs,
            barBeats = barBeats,
            sectionBars = intArrayOf(0, 8, 16, 24),
            key = "A minor",
            keyConfidence = 0.85f,
            leadingSilenceEndMs = 0L,
            trailingSilenceStartMs = durationMs,
            energy = FloatArray(seconds) { if (it in 15..165) 0.78f else 0.45f },
            bass = FloatArray(seconds) { 0.65f },
            brightness = FloatArray(seconds) { 0.55f },
            vibe = Vibe(energy = 0.72f, danceability = 0.88f, brightness = 0.55f, bassWeight = 0.65f, minor = true),
            vocal = FloatArray(seconds) { 0.2f },
            waveform = FloatArray(0)
        )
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
        private var lastFrameBytes = 4
        private var listener: AudioSink.Listener? = null
        private var attrs = AudioAttributes.DEFAULT
        private var params = PlaybackParameters.DEFAULT

        override fun setListener(listener: AudioSink.Listener) { this.listener = listener }
        override fun supportsFormat(format: Format): Boolean = format.sampleMimeType == MimeTypes.AUDIO_RAW
        override fun getFormatSupport(format: Format): Int = AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
        override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
            lastFrameBytes = (inputFormat.channelCount * YangCrossfadeMixer.sampleBytes(inputFormat.pcmEncoding)).coerceAtLeast(1)
        }
        override fun play() { }
        override fun pause() { }
        override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
            val frames = buffer.remaining() / lastFrameBytes
            buffer.position(buffer.position() + frames * lastFrameBytes)
            return true
        }
        override fun playToEndOfStream() { }
        override fun isEnded(): Boolean = false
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
        override fun flush() { flushCount++ }
        override fun reset() { flush() }
        override fun release() { }
    }
}
