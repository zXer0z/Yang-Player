package com.yang.player.lyrics

import android.media.AudioDeviceInfo
import androidx.media3.common.AudioAttributes
import androidx.media3.common.AuxEffectInfo
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import com.yang.player.audio.DeckRole
import com.yang.player.audio.YangCrossfadeBus
import com.yang.player.crossmix.CrossmixRole
import com.yang.player.crossmix.FxParams
import com.yang.player.crossmix.TransportEffect
import com.yang.player.crossmix.evaluate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

@OptIn(UnstableApi::class)
class LyricsAndTransportTest {

    @Test
    fun allTransportEffectsEvaluateFiniteBoundedParams() {
        val params = FxParams()
        for (effect in TransportEffect.entries) {
            for (role in CrossmixRole.entries) {
                for (step in 0..20) {
                    val p = step / 20f
                    effect.evaluate(role, p, 900f, params)
                    assertTrue("${effect.name}/$role p=$p gain finite", params.gain.isFinite() && params.gain in 0f..1f)
                    assertTrue("${effect.name}/$role p=$p lowCut finite", params.lowCutHz.isFinite() && params.lowCutHz >= 0f)
                    assertTrue("${effect.name}/$role p=$p highCut finite", params.highCutHz.isFinite() && params.highCutHz >= 0f)
                    assertTrue("${effect.name}/$role p=$p echoSend finite", params.echoSend.isFinite() && params.echoSend in 0f..1f)
                    assertTrue("${effect.name}/$role p=$p reverbSend finite", params.reverbSend.isFinite() && params.reverbSend in 0f..1f)
                }
            }
        }
    }

    @Test
    fun cleanTitleAndArtistStripVideoNoise() {
        assertEquals("Midnight City", OnlineLyricsProviders.cleanTitle("Midnight City (Official Music Video)"))
        assertEquals("Blinding Lights", OnlineLyricsProviders.cleanTitle("Blinding Lights [Lyrics]"))
        assertEquals("Daft Punk", OnlineLyricsProviders.cleanArtist("Daft Punk - Topic"))
        assertEquals("The Weeknd", OnlineLyricsProviders.cleanArtist("The WeekndVEVO"))
        assertEquals("Bad Bunny", OnlineLyricsProviders.cleanArtist("Bad Bunny feat. J Balvin"))
        assertEquals("", OnlineLyricsProviders.cleanArtist("<unknown>"))
    }

    @Test
    fun plainSyncedLrcDetectsIntroAndLongGaps() {
        val doc = LyricsDocument(
            lines = listOf(
                LyricLine("First line", startMs = 7_500L),
                LyricLine("Second line", startMs = 12_000L),
                LyricLine("After solo", startMs = 24_000L)
            )
        )
        assertEquals(2, doc.instrumentalBreaks.size)
        assertEquals(0L, doc.instrumentalBreaks[0].startMs)
        assertEquals(7_500L, doc.instrumentalBreaks[0].endMs)
        assertEquals(0, doc.instrumentalBreaks[0].nextLineIndex)
        assertEquals(15_500L, doc.instrumentalBreaks[1].startMs)
        assertEquals(24_000L, doc.instrumentalBreaks[1].endMs)
        assertEquals(2, doc.instrumentalBreaks[1].nextLineIndex)
    }

    @Test
    fun busTransportMoveTapeStopCompletesWithoutNan() {
        val received = mutableListOf<Float>()
        val fakeSink = object : AudioSink {
            override fun setListener(listener: AudioSink.Listener) {}
            override fun supportsFormat(format: Format): Boolean = true
            override fun getFormatSupport(format: Format): Int = AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
            override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {}
            override fun play() {}
            override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
                val dup = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
                while (dup.remaining() >= 4) {
                    received += dup.float
                }
                buffer.position(buffer.limit())
                return true
            }
            override fun playToEndOfStream() {}
            override fun isEnded(): Boolean = false
            override fun hasPendingData(): Boolean = false
            override fun getCurrentPositionUs(sourceEnded: Boolean): Long = 0L
            override fun handleDiscontinuity() {}
            override fun setPlaybackParameters(playbackParameters: PlaybackParameters) {}
            override fun getPlaybackParameters(): PlaybackParameters = PlaybackParameters.DEFAULT
            override fun setSkipSilenceEnabled(skipSilenceEnabled: Boolean) {}
            override fun getSkipSilenceEnabled(): Boolean = false
            override fun setAudioAttributes(audioAttributes: AudioAttributes) {}
            override fun getAudioAttributes(): AudioAttributes = AudioAttributes.DEFAULT
            override fun setAudioSessionId(audioSessionId: Int) {}
            override fun setAuxEffectInfo(auxEffectInfo: AuxEffectInfo) {}
            override fun setPreferredDevice(audioDeviceInfo: AudioDeviceInfo?) {}
            override fun enableTunnelingV21() {}
            override fun disableTunneling() {}
            override fun setVolume(volume: Float) {}
            override fun pause() {}
            override fun flush() {}
            override fun reset() {}
        }

        val bus = YangCrossfadeBus(fakeSink, bufferedDurationUsProvider = { 0L })
        val deck = bus.createDeckSink(DeckRole.SOLO_DRIVER)
        val fmt = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setSampleRate(48_000)
            .setChannelCount(2)
            .setPcmEncoding(C.ENCODING_PCM_FLOAT)
            .build()
        deck.configure(fmt, 0, null)
        deck.play()

        var completed = false
        bus.beginTransportMove(TransportEffect.TAPE_STOP, CrossmixRole.Outgoing, 400) {
            completed = true
        }
        assertTrue(bus.hasActiveTransportMove())

        val blockFrames = 512
        val buf = ByteBuffer.allocateDirect(blockFrames * 2 * 4).order(ByteOrder.LITTLE_ENDIAN)
        var phase = 0.0
        repeat(45) {
            buf.clear()
            repeat(blockFrames) {
                val s = (sin(phase) * 0.45).toFloat()
                phase += 2.0 * PI * 440.0 / 48_000.0
                buf.putFloat(s)
                buf.putFloat(s)
            }
            buf.flip()
            deck.handleBuffer(buf, 0L, 1)
        }

        assertTrue("Expected TAPE_STOP onComplete callback", completed)
        assertFalse("Expected transport move cleared after completion", bus.hasActiveTransportMove())
        assertTrue("Expected processed audio samples", received.isNotEmpty())
        assertTrue("All samples must be finite", received.all { it.isFinite() })
    }
}
