package com.yang.player.audio

import android.media.AudioDeviceInfo
import android.os.SystemClock
import androidx.media3.common.AudioAttributes
import androidx.media3.common.AuxEffectInfo
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min

/**
 * Shared PCM crossfade mixer positioned upstream of the single active output AudioSink.
 * Keeps Yin Control and Yang Hi-Fi DSP open across transitions with zero dropout.
 */
@UnstableApi
class YangCrossfadeMixer {
    val sinkLock = Any()
    private val ringLock = Any()

    // Ring buffer holding interleaved stereo float frames from the outgoing track.
    private val ringData = FloatArray(RING_FRAMES * 2)
    private var ringReadPos = 0
    private var ringWritePos = 0
    private var ringCount = 0

    @Volatile private var captureRate = 48000
    private var resamplePhase = 0.0
    private var hasCurFrame = false
    private var curL = 0f
    private var curR = 0f
    private var hasNextFrame = false
    private var nextL = 0f
    private var nextR = 0f

    @Volatile var active = false
        private set
    @Volatile var primarySwitching = false
    @Volatile var captureTargetUs: Long = C.TIME_UNSET
    @Volatile var outGain = 0f
        private set
    @Volatile var inGain = 1f
        private set

    private val lockState = Any()

    fun beginCrossfade() {
        synchronized(lockState) {
            outGain = 1f
            inGain = 0f
            primarySwitching = true
            active = true
        }
    }

    fun updateGains(outgoingGain: Float, incomingGain: Float) {
        outGain = outgoingGain.coerceIn(0f, 1f)
        inGain = incomingGain.coerceIn(0f, 1f)
    }

    fun endCrossfade() {
        synchronized(lockState) {
            active = false
            primarySwitching = false
            captureTargetUs = C.TIME_UNSET
            outGain = 0f
            inGain = 1f
        }
        resetOutgoing()
    }

    /** Discards `ms` milliseconds from the head of the outgoing ring buffer (absorbs poll overshoot). */
    fun discardOutgoingMs(ms: Long) {
        if (ms <= 0L) return
        val rate = captureRate.coerceAtLeast(8000)
        val drop = ((ms * rate) / 1000L).toInt().coerceAtLeast(0)
        if (drop == 0) return
        synchronized(ringLock) {
            val actual = min(drop, ringCount)
            if (actual > 0) {
                ringReadPos = (ringReadPos + actual) % RING_FRAMES
                ringCount -= actual
            }
            resamplePhase = 0.0
            hasCurFrame = false
            hasNextFrame = false
            curL = 0f
            curR = 0f
            nextL = 0f
            nextR = 0f
        }
    }

    fun bufferedMs(): Long {
        val count = synchronized(ringLock) { ringCount }
        val rate = captureRate.coerceAtLeast(8000)
        return count * 1000L / rate
    }

    fun resetOutgoing(clearTarget: Boolean = true) {
        if (clearTarget) captureTargetUs = C.TIME_UNSET
        synchronized(ringLock) {
            ringReadPos = 0
            ringWritePos = 0
            ringCount = 0
            resamplePhase = 0.0
            hasCurFrame = false
            hasNextFrame = false
            curL = 0f
            curR = 0f
            nextL = 0f
            nextR = 0f
        }
    }

    /** Captures decoded PCM from the outgoing deck into the stereo float ring buffer. */
    fun offerOutgoingPcm(buffer: ByteBuffer, sampleRate: Int, channels: Int, pcmEncoding: Int): Boolean {
        val frameBytes = channels * sampleBytes(pcmEncoding)
        if (frameBytes <= 0 || !buffer.hasRemaining()) return true
        val frames = buffer.remaining() / frameBytes
        if (frames <= 0) return true

        val safeRate = sampleRate.coerceIn(8000, 384000)
        captureRate = safeRate
        val softCap = min(RING_FRAMES - 1024, (safeRate * 1.5).toInt())

        synchronized(ringLock) {
            if (ringCount + frames > softCap) return false

            val dup = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until frames) {
                var l = 0f
                var r = 0f
                for (ch in 0 until channels) {
                    val sample = readSample(dup, pcmEncoding)
                    if (ch == 0) l = sample
                    if (ch == 1) r = sample
                }
                if (channels == 1) r = l

                val idx = ringWritePos * 2
                ringData[idx] = l
                ringData[idx + 1] = r
                ringWritePos = (ringWritePos + 1) % RING_FRAMES
            }
            ringCount += frames
        }
        return true
    }

    /**
     * Mixes `src * inGain + outgoingRing * outGain` into `dst`, advancing `src` to its limit.
     * `dst` is cleared, populated in the same PCM format/endianness, and flipped ready to read.
     */
    fun mixIntoPcm(
        src: ByteBuffer,
        dst: ByteBuffer,
        sampleRate: Int,
        channels: Int,
        pcmEncoding: Int
    ): Int {
        val bytesPerSample = sampleBytes(pcmEncoding)
        val frameBytes = channels * bytesPerSample
        val frames = src.remaining() / frameBytes
        if (frames <= 0) {
            dst.clear()
            dst.limit(0)
            return 0
        }

        val dup = src.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        dst.order(ByteOrder.LITTLE_ENDIAN)
        dst.clear()

        val gIn = inGain
        val gOut = outGain
        val step = captureRate.toDouble() / sampleRate.coerceAtLeast(8000).toDouble()

        synchronized(ringLock) {
            for (i in 0 until frames) {
                val (ol, or) = nextResampledStereoLocked(step)
                val addL = ol * gOut
                val addR = or * gOut

                for (ch in 0 until channels) {
                    val inSample = readSample(dup, pcmEncoding)
                    val outAdd = when {
                        ch == 0 -> addL
                        ch == 1 -> addR
                        else -> 0f
                    }
                    val mixed = (inSample * gIn + outAdd).coerceIn(-1f, 1f)
                    writeSample(dst, pcmEncoding, mixed)
                }
            }
        }

        src.position(src.position() + frames * frameBytes)
        dst.flip()
        return frames
    }

    /** Pulls `maxFrames` of outgoing Track 1 scaled by `outGain` into `dst` (used during Track 1->2 handoff). */
    fun pullOutgoingIntoPcm(
        dst: ByteBuffer,
        maxFrames: Int,
        sampleRate: Int,
        channels: Int,
        pcmEncoding: Int
    ): Int {
        if (maxFrames <= 0) {
            dst.clear()
            dst.limit(0)
            return 0
        }

        dst.order(ByteOrder.LITTLE_ENDIAN)
        dst.clear()
        val gOut = outGain
        val step = captureRate.toDouble() / sampleRate.coerceAtLeast(8000).toDouble()
        var produced = 0

        synchronized(ringLock) {
            while (produced < maxFrames && (ringCount > 0 || hasNextFrame)) {
                val (ol, or) = nextResampledStereoLocked(step)
                val l = (ol * gOut).coerceIn(-1f, 1f)
                val r = (or * gOut).coerceIn(-1f, 1f)
                for (ch in 0 until channels) {
                    val sample = when (ch) {
                        0 -> l
                        1 -> r
                        else -> 0f
                    }
                    writeSample(dst, pcmEncoding, sample)
                }
                produced++
            }
        }

        dst.flip()
        return produced
    }

    private fun nextResampledStereoLocked(step: Double): Pair<Float, Float> {
        if (!hasCurFrame) {
            if (!popRawLocked(false)) return 0f to 0f
        }
        if (!hasNextFrame) {
            popRawLocked(true)
        }
        val t = resamplePhase.toFloat().coerceIn(0f, 1f)
        val l = if (hasNextFrame) curL + (nextL - curL) * t else curL
        val r = if (hasNextFrame) curR + (nextR - curR) * t else curR

        resamplePhase += step
        while (resamplePhase >= 1.0) {
            resamplePhase -= 1.0
            if (hasNextFrame) {
                curL = nextL
                curR = nextR
                hasNextFrame = false
                popRawLocked(true)
            } else {
                hasCurFrame = false
                if (!popRawLocked(false)) break
                popRawLocked(true)
            }
        }
        return l to r
    }

    private fun popRawLocked(intoNext: Boolean): Boolean {
        if (ringCount <= 0) return false
        val idx = ringReadPos * 2
        val l = ringData[idx]
        val r = ringData[idx + 1]
        ringReadPos = (ringReadPos + 1) % RING_FRAMES
        ringCount--
        if (intoNext) {
            nextL = l
            nextR = r
            hasNextFrame = true
        } else {
            curL = l
            curR = r
            hasCurFrame = true
        }
        return true
    }

    companion object {
        private const val RING_FRAMES = 256 * 1024

        fun sampleBytes(pcmEncoding: Int): Int = when (pcmEncoding) {
            C.ENCODING_PCM_8BIT -> 1
            C.ENCODING_PCM_16BIT -> 2
            C.ENCODING_PCM_24BIT -> 3
            C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT -> 4
            else -> 0
        }

        internal fun readSample(buf: ByteBuffer, encoding: Int): Float = when (encoding) {
            C.ENCODING_PCM_8BIT -> ((buf.get().toInt() and 0xff) - 128) / 128f
            C.ENCODING_PCM_16BIT -> buf.getShort() / 32768f
            C.ENCODING_PCM_24BIT -> {
                val b0 = buf.get().toInt() and 0xff
                val b1 = buf.get().toInt() and 0xff
                val b2 = buf.get().toInt()
                val raw = b0 or (b1 shl 8) or (b2 shl 16)
                raw / 8388608f
            }
            C.ENCODING_PCM_32BIT -> buf.getInt() / 2147483648f
            C.ENCODING_PCM_FLOAT -> buf.getFloat()
            else -> 0f
        }

        internal fun writeSample(buf: ByteBuffer, encoding: Int, sample: Float) {
            val s = sample.coerceIn(-1f, 1f)
            when (encoding) {
                C.ENCODING_PCM_8BIT -> {
                    val v = ((s * 127f).toInt() + 128).coerceIn(0, 255)
                    buf.put(v.toByte())
                }
                C.ENCODING_PCM_16BIT -> {
                    val v = (s * 32767f).toInt().coerceIn(-32768, 32767)
                    buf.putShort(v.toShort())
                }
                C.ENCODING_PCM_24BIT -> {
                    val v = (s * 8388607f).toInt().coerceIn(-8388608, 8388607)
                    buf.put((v and 0xff).toByte())
                    buf.put(((v ushr 8) and 0xff).toByte())
                    buf.put(((v ushr 16) and 0xff).toByte())
                }
                C.ENCODING_PCM_32BIT -> {
                    val v = (s * 2147483647.0).toLong().coerceIn(-2147483648L, 2147483647L).toInt()
                    buf.putInt(v)
                }
                C.ENCODING_PCM_FLOAT -> buf.putFloat(s)
            }
        }
    }
}

/**
 * Primary AudioSink wrapper that keeps the single Yin/Yang DSP pipeline open during crossfades
 * and pumps pre-buffered Track 1 audio across the Track 1 -> Track 2 player seek gap.
 */
@UnstableApi
internal class PrimaryMixingAudioSink(
    private val delegate: AudioSink,
    private val mixer: YangCrossfadeMixer,
    private val nextRoomStore: NextRoomStore? = null
) : AudioSink by delegate {

    private val nextRoomProcessor = NextRoomProcessor()
    private var configuredRate = 0
    private var configuredChannels = 0
    private var configuredEncoding = 0
    private var lastPtsUs = 0L
    private var clockOffsetUs = 0L
    @Volatile private var awaitingFirstIncomingPts = false
    @Volatile private var lastNextRoomEnabled = false

    private var pendingMixed: ByteBuffer = ByteBuffer.allocateDirect(64 * 1024).order(ByteOrder.LITTLE_ENDIAN).apply { limit(0) }
    private var pendingStage: ByteBuffer = ByteBuffer.allocateDirect(64 * 1024).order(ByteOrder.LITTLE_ENDIAN).apply { limit(0) }
    private var pendingMixedPtsUs = 0L
    private var pendingAccessUnitCount = 1

    @Volatile private var gapThreadRunning = false
    private var gapThread: Thread? = null

    override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
        synchronized(mixer.sinkLock) {
            if (mixer.active
                && inputFormat.sampleRate == configuredRate
                && inputFormat.channelCount == configuredChannels
                && inputFormat.pcmEncoding == configuredEncoding
                && configuredRate > 0
            ) {
                // Keep YinAudioSink / YangAudioSink open without teardown when formats match.
                return
            }
            stopGapPump()
            pendingMixed.clear()
            pendingMixed.limit(0)
            clockOffsetUs = 0L
            awaitingFirstIncomingPts = false
            nextRoomProcessor.reset()
            configuredRate = inputFormat.sampleRate
            configuredChannels = inputFormat.channelCount
            configuredEncoding = inputFormat.pcmEncoding
            delegate.configure(inputFormat, specifiedBufferSize, outputChannels)
        }
    }

    override fun handleBuffer(
        buffer: ByteBuffer,
        presentationTimeUs: Long,
        encodedAccessUnitCount: Int
    ): Boolean {
        val nextRoomCfg = nextRoomStore?.current()
        val nextRoomOn = nextRoomCfg?.enabled == true
        val needProcessing = mixer.active || nextRoomOn

        if (!needProcessing) {
            if (lastNextRoomEnabled) {
                lastNextRoomEnabled = false
                nextRoomProcessor.reset()
            }
            stopGapPump()
            pendingMixed.clear()
            pendingMixed.limit(0)
            synchronized(mixer.sinkLock) {
                if (awaitingFirstIncomingPts) {
                    val delegateNowUs = delegate.getCurrentPositionUs(false)
                    clockOffsetUs = if (delegateNowUs != AudioSink.CURRENT_POSITION_NOT_SET) {
                        delegateNowUs - presentationTimeUs
                    } else {
                        0L
                    }
                    awaitingFirstIncomingPts = false
                }
                lastPtsUs = presentationTimeUs
                return delegate.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
            }
        }
        if (nextRoomOn && !lastNextRoomEnabled) {
            lastNextRoomEnabled = true
            nextRoomProcessor.reset()
        }

        synchronized(mixer.sinkLock) {
            stopGapPump()
            mixer.primarySwitching = false
            if (awaitingFirstIncomingPts) {
                val delegateNowUs = delegate.getCurrentPositionUs(false)
                clockOffsetUs = if (delegateNowUs != AudioSink.CURRENT_POSITION_NOT_SET) {
                    delegateNowUs - presentationTimeUs
                } else {
                    0L
                }
                awaitingFirstIncomingPts = false
            }

            if (pendingMixed.hasRemaining()) {
                val flushed = delegate.handleBuffer(pendingMixed, pendingMixedPtsUs, pendingAccessUnitCount)
                if (!flushed || pendingMixed.hasRemaining()) return false
            }

            if (!buffer.hasRemaining()) return true

            val needed = buffer.remaining()
            if (pendingMixed.capacity() < needed) {
                pendingMixed = ByteBuffer.allocateDirect(max(needed, 64 * 1024)).order(ByteOrder.LITTLE_ENDIAN)
            }
            if (mixer.active && nextRoomOn) {
                if (pendingStage.capacity() < needed) {
                    pendingStage = ByteBuffer.allocateDirect(max(needed, 64 * 1024)).order(ByteOrder.LITTLE_ENDIAN)
                }
                mixer.mixIntoPcm(buffer, pendingStage, configuredRate, configuredChannels, configuredEncoding)
                nextRoomProcessor.processPcm(
                    pendingStage, pendingMixed, configuredRate, configuredChannels, configuredEncoding,
                    nextRoomCfg!!.intensity
                )
            } else if (mixer.active) {
                mixer.mixIntoPcm(buffer, pendingMixed, configuredRate, configuredChannels, configuredEncoding)
            } else {
                nextRoomProcessor.processPcm(
                    buffer, pendingMixed, configuredRate, configuredChannels, configuredEncoding,
                    nextRoomCfg!!.intensity
                )
            }
            pendingMixedPtsUs = presentationTimeUs
            pendingAccessUnitCount = encodedAccessUnitCount
            lastPtsUs = presentationTimeUs

            val consumed = delegate.handleBuffer(pendingMixed, pendingMixedPtsUs, pendingAccessUnitCount)
            return consumed && !pendingMixed.hasRemaining()
        }
    }

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
        synchronized(mixer.sinkLock) {
            if (awaitingFirstIncomingPts) return AudioSink.CURRENT_POSITION_NOT_SET
            val raw = delegate.getCurrentPositionUs(sourceEnded)
            if (raw == AudioSink.CURRENT_POSITION_NOT_SET) return AudioSink.CURRENT_POSITION_NOT_SET
            return (raw - clockOffsetUs).coerceAtLeast(0L)
        }
    }

    override fun flush() {
        synchronized(mixer.sinkLock) {
            if (mixer.active && configuredRate > 0 && configuredChannels > 0) {
                // Preserve the active DSP stream during Track 1 -> Track 2 seek; synchronize clock on Track 2's first buffer.
                awaitingFirstIncomingPts = true
                mixer.primarySwitching = true
                startGapPump()
                return
            }
            stopGapPump()
            pendingMixed.clear()
            pendingMixed.limit(0)
            clockOffsetUs = 0L
            awaitingFirstIncomingPts = false
            nextRoomProcessor.reset()
            delegate.flush()
        }
    }

    override fun play() {
        synchronized(mixer.sinkLock) {
            delegate.play()
        }
    }

    override fun pause() {
        stopGapPump()
        synchronized(mixer.sinkLock) {
            delegate.pause()
        }
    }

    override fun reset() {
        stopGapPump()
        synchronized(mixer.sinkLock) {
            pendingMixed.clear()
            pendingMixed.limit(0)
            configuredRate = 0
            configuredChannels = 0
            configuredEncoding = 0
            clockOffsetUs = 0L
            awaitingFirstIncomingPts = false
            nextRoomProcessor.reset()
            delegate.reset()
        }
    }

    override fun release() {
        stopGapPump()
        synchronized(mixer.sinkLock) {
            delegate.release()
        }
    }

    private fun startGapPump() {
        if (gapThreadRunning) return
        gapThreadRunning = true
        val rate = configuredRate.coerceAtLeast(8000)
        val channels = configuredChannels.coerceAtLeast(1)
        val encoding = configuredEncoding
        val bytesPerFrame = channels * max(1, YangCrossfadeMixer.sampleBytes(encoding))
        val chunkFrames = max(256, rate / 100)

        gapThread = Thread({
            var gapBuf = ByteBuffer.allocateDirect(chunkFrames * bytesPerFrame * 2).order(ByteOrder.LITTLE_ENDIAN)
            var roomGapBuf = ByteBuffer.allocateDirect(chunkFrames * bytesPerFrame * 2).order(ByteOrder.LITTLE_ENDIAN)
            gapBuf.limit(0)
            roomGapBuf.limit(0)
            while (gapThreadRunning && mixer.active && mixer.primarySwitching) {
                var pushed = false
                synchronized(mixer.sinkLock) {
                    if (!gapThreadRunning || !mixer.active || !mixer.primarySwitching) return@synchronized
                    val nr = nextRoomStore?.current()
                    val nrOn = nr?.enabled == true
                    val activeBuf = if (nrOn) roomGapBuf else gapBuf
                    if (!activeBuf.hasRemaining()) {
                        if (gapBuf.capacity() < chunkFrames * bytesPerFrame) {
                            gapBuf = ByteBuffer.allocateDirect(chunkFrames * bytesPerFrame).order(ByteOrder.LITTLE_ENDIAN)
                        }
                        val frames = mixer.pullOutgoingIntoPcm(gapBuf, chunkFrames, rate, channels, encoding)
                        if (nrOn && frames > 0) {
                            if (roomGapBuf.capacity() < gapBuf.remaining()) {
                                roomGapBuf = ByteBuffer.allocateDirect(gapBuf.remaining()).order(ByteOrder.LITTLE_ENDIAN)
                            }
                            nextRoomProcessor.processPcm(gapBuf, roomGapBuf, rate, channels, encoding, nr!!.intensity)
                        }
                        if (frames > 0) {
                            lastPtsUs += frames * 1_000_000L / rate
                        }
                    }
                    val toWrite = if (nrOn) roomGapBuf else gapBuf
                    if (toWrite.hasRemaining()) {
                        delegate.handleBuffer(toWrite, lastPtsUs, 1)
                        pushed = true
                    }
                }
                val stillHas = if (nextRoomStore?.current()?.enabled == true) roomGapBuf.hasRemaining() else gapBuf.hasRemaining()
                SystemClock.sleep(if (pushed && !stillHas) 5L else 10L)
            }
        }, "YangCrossfadeGap").apply { start() }
    }

    private fun stopGapPump() {
        gapThreadRunning = false
        gapThread = null
    }
}

/** Software-only AudioSink for the outgoing crossfade deck; writes PCM into YangCrossfadeMixer only. */
@UnstableApi
internal class CaptureAudioSink(
    private val mixer: YangCrossfadeMixer
) : AudioSink {
    private var listener: AudioSink.Listener? = null
    private var format: Format? = null
    private var audioAttributes = AudioAttributes.DEFAULT
    private var playbackParameters = PlaybackParameters.DEFAULT
    private var skipSilence = false
    private var playing = false
    private var ended = false
    private var anchorUs = C.TIME_UNSET
    private var writtenFrames = 0L

    override fun setListener(listener: AudioSink.Listener) {
        this.listener = listener
    }

    override fun supportsFormat(format: Format): Boolean =
        getFormatSupport(format) != AudioSink.SINK_FORMAT_UNSUPPORTED

    override fun getFormatSupport(format: Format): Int =
        if (format.sampleMimeType == MimeTypes.AUDIO_RAW &&
            format.channelCount in 1..8 &&
            YangCrossfadeMixer.sampleBytes(format.pcmEncoding) > 0
        ) AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY else AudioSink.SINK_FORMAT_UNSUPPORTED

    override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
        format = inputFormat
        ended = false
        anchorUs = C.TIME_UNSET
        writtenFrames = 0L
        mixer.resetOutgoing(clearTarget = false)
    }

    override fun play() {
        playing = true
    }

    override fun pause() {
        playing = false
    }

    override fun handleBuffer(
        buffer: ByteBuffer,
        presentationTimeUs: Long,
        encodedAccessUnitCount: Int
    ): Boolean {
        val input = format ?: return false
        if (!buffer.hasRemaining()) return true
        val frameBytes = input.channelCount * YangCrossfadeMixer.sampleBytes(input.pcmEncoding)
        if (frameBytes <= 0) return true
        val sampleRate = input.sampleRate.coerceAtLeast(8000)
        val totalFrames = buffer.remaining() / frameBytes
        if (totalFrames <= 0) {
            buffer.position(buffer.limit())
            return true
        }

        // Discard decoder keyframe pre-roll before captureTargetUs so crossfade starts at the exact sample.
        val targetUs = mixer.captureTargetUs
        if (targetUs != C.TIME_UNSET) {
            val bufferEndUs = presentationTimeUs + (totalFrames * 1_000_000L / sampleRate)
            if (bufferEndUs <= targetUs) {
                buffer.position(buffer.limit())
                return true
            }
            if (presentationTimeUs < targetUs) {
                val skipFrames = (((targetUs - presentationTimeUs) * sampleRate) / 1_000_000L)
                    .toInt()
                    .coerceIn(0, totalFrames)
                buffer.position(buffer.position() + skipFrames * frameBytes)
            }
            mixer.captureTargetUs = C.TIME_UNSET
        }

        if (!buffer.hasRemaining()) return true
        val frames = buffer.remaining() / frameBytes
        if (anchorUs == C.TIME_UNSET) anchorUs = presentationTimeUs
        if (!mixer.offerOutgoingPcm(buffer, sampleRate, input.channelCount, input.pcmEncoding)) {
            return false
        }
        buffer.position(buffer.position() + frames * frameBytes)
        writtenFrames += frames
        return true
    }

    override fun playToEndOfStream() {
        ended = true
    }

    override fun isEnded(): Boolean = ended

    override fun hasPendingData(): Boolean = false

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
        val input = format ?: return AudioSink.CURRENT_POSITION_NOT_SET
        if (anchorUs == C.TIME_UNSET) return AudioSink.CURRENT_POSITION_NOT_SET
        return anchorUs + (writtenFrames * 1_000_000L / input.sampleRate.coerceAtLeast(8000))
    }

    override fun handleDiscontinuity() { }

    override fun setPlaybackParameters(playbackParameters: PlaybackParameters) {
        this.playbackParameters = playbackParameters
    }

    override fun getPlaybackParameters(): PlaybackParameters = playbackParameters

    override fun setSkipSilenceEnabled(skipSilenceEnabled: Boolean) {
        skipSilence = skipSilenceEnabled
        listener?.onSkipSilenceEnabledChanged(false)
    }

    override fun getSkipSilenceEnabled(): Boolean = skipSilence

    override fun setAudioAttributes(audioAttributes: AudioAttributes) {
        this.audioAttributes = audioAttributes
    }

    override fun getAudioAttributes(): AudioAttributes = audioAttributes

    override fun setAudioSessionId(audioSessionId: Int) { }

    override fun setAuxEffectInfo(auxEffectInfo: AuxEffectInfo) { }

    override fun setPreferredDevice(audioDeviceInfo: AudioDeviceInfo?) { }

    override fun enableTunnelingV21() { }

    override fun disableTunneling() { }

    override fun setVolume(volume: Float) { }

    override fun flush() {
        ended = false
        anchorUs = C.TIME_UNSET
        writtenFrames = 0L
        mixer.resetOutgoing(clearTarget = false)
    }

    override fun reset() {
        flush()
        format = null
    }

    override fun release() {
        reset()
    }
}
