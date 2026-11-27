package com.yang.player.audio

import androidx.media3.common.Format
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.audio.AudioProcessingPipeline
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.audio.ToInt16PcmAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import com.google.common.collect.ImmutableList
import java.nio.ByteBuffer

/** Stretches decoded PCM before the app's selected audio engine and maps its clock back to media time. */
@UnstableApi
internal class PlaybackSpeedAudioSink(private val sink: AudioSink) : AudioSink by sink {
    private val sonic = SonicAudioProcessor()
    private val pipeline = AudioProcessingPipeline(ImmutableList.of(ToInt16PcmAudioProcessor(), sonic))
    private var format: Format? = null
    private var channelMap: IntArray? = null
    private var bufferSize = 0
    private var requested = PlaybackParameters.DEFAULT
    private var active = PlaybackParameters.DEFAULT
    private var pending = AudioProcessor.EMPTY_BUFFER
    private var outputFormat = AudioProcessor.AudioFormat.NOT_SET
    private var firstInputTimeUs = AudioSink.CURRENT_POSITION_NOT_SET
    private var outputFrames = 0L
    private var outputSize = 0
    private var endQueued = false

    override fun setPlaybackParameters(playbackParameters: PlaybackParameters) {
        requested = playbackParameters
    }

    override fun getPlaybackParameters(): PlaybackParameters = requested

    override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
        format = inputFormat
        bufferSize = specifiedBufferSize
        channelMap = outputChannels
        configureSpeed(inputFormat)
    }

    private fun configureSpeed(input: Format) {
        active = requested
        clearTiming()
        if (active == PlaybackParameters.DEFAULT) {
            pipeline.reset()
            sink.configure(input, bufferSize, channelMap)
            return
        }
        try {
            sonic.setSpeed(active.speed)
            sonic.setPitch(active.pitch)
            outputFormat = pipeline.configure(AudioProcessor.AudioFormat(input.sampleRate, input.channelCount, input.pcmEncoding))
            pipeline.flush()
        } catch (error: AudioProcessor.UnhandledAudioFormatException) {
            throw AudioSink.ConfigurationException(error, input)
        }
        sink.configure(input.buildUpon().setPcmEncoding(outputFormat.encoding).build(), bufferSize, channelMap)
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        if (requested != active) {
            val input = format ?: return false
            sink.flush()
            configureSpeed(input)
        }
        if (active == PlaybackParameters.DEFAULT) return sink.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        if (!drainOutput()) return false
        if (firstInputTimeUs == AudioSink.CURRENT_POSITION_NOT_SET) firstInputTimeUs = presentationTimeUs
        pipeline.queueInput(buffer)
        return drainOutput() && !buffer.hasRemaining()
    }

    private fun drainOutput(): Boolean {
        while (true) {
            if (!pending.hasRemaining()) {
                pending = pipeline.output
                outputSize = pending.remaining()
                if (outputSize == 0) return true
            }
            val timeUs = firstInputTimeUs + outputFrames * 1_000_000L / outputFormat.sampleRate
            if (!sink.handleBuffer(pending, timeUs, 1)) return false
            outputFrames += outputSize / outputFormat.bytesPerFrame
        }
    }

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
        val position = sink.getCurrentPositionUs(sourceEnded)
        if (active == PlaybackParameters.DEFAULT || position == AudioSink.CURRENT_POSITION_NOT_SET ||
            firstInputTimeUs == AudioSink.CURRENT_POSITION_NOT_SET) return position
        return firstInputTimeUs + ((position - firstInputTimeUs).coerceAtLeast(0) * active.speed.toDouble()).toLong()
    }

    override fun playToEndOfStream() {
        if (active != PlaybackParameters.DEFAULT) {
            if (!endQueued) {
                pipeline.queueEndOfStream()
                endQueued = true
            }
            if (!drainOutput() || !pipeline.isEnded) return
        }
        sink.playToEndOfStream()
    }

    override fun hasPendingData(): Boolean = pending.hasRemaining() || sink.hasPendingData()

    override fun isEnded(): Boolean =
        (active == PlaybackParameters.DEFAULT || (endQueued && pipeline.isEnded && !pending.hasRemaining())) && sink.isEnded

    override fun handleDiscontinuity() {
        if (active != PlaybackParameters.DEFAULT) flush()
        sink.handleDiscontinuity()
    }

    override fun flush() {
        if (active != PlaybackParameters.DEFAULT) pipeline.flush()
        clearTiming()
        sink.flush()
    }

    private fun clearTiming() {
        pending = AudioProcessor.EMPTY_BUFFER
        firstInputTimeUs = AudioSink.CURRENT_POSITION_NOT_SET
        outputFrames = 0
        outputSize = 0
        endQueued = false
    }

    override fun reset() {
        clearTiming()
        pipeline.reset()
        format = null
        active = PlaybackParameters.DEFAULT
        sink.reset()
    }

    override fun release() {
        reset()
        sink.release()
    }
}
