package com.yang.player.audio

import android.content.Context
import android.media.AudioDeviceInfo
import androidx.media3.common.AudioAttributes
import androidx.media3.common.AuxEffectInfo
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import com.yang.player.crossmix.CrossmixDeckDsp
import com.yang.player.crossmix.CrossmixRole
import com.yang.player.crossmix.CrossmixStyle
import com.yang.player.crossmix.FxParams
import com.yang.player.crossmix.TransportEffect
import com.yang.player.crossmix.evaluate
import com.yang.player.crossmix.headroom
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * Shared PCM crossfade mixer utility holding sample format conversion helpers and a stereo
 * float ring buffer.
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

    /** Discards `ms` milliseconds from the head of the outgoing ring buffer. */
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

    /** Pulls `maxFrames` of outgoing Track 1 scaled by `outGain` into `dst`. */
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

enum class DeckRole {
    SOLO_DRIVER,
    OUTGOING_DRIVER,
    STANDBY,
    INCOMING_FEEDER,
    INACTIVE
}

/** Beat-clock script for Mochy-Music Crossmix DSP running inside `YangCrossfadeBus`. */
data class CrossmixBusScript(
    val style: CrossmixStyle,
    val variation: Int = 0,
    val lengthBeats: Float = 16f,
    val swapBeat: Float = style.swapAt(16).toFloat(),
    val tailBeats: Int = style.tailBeats,
    val beatMs: Double = 500.0,
    val inMusicalBeatMs: Double = beatMs,
    val yieldAmount: Float = 0f,
    val inSpeed: Float = 1f
)

/**
 * Dual-player PCM mixing bus positioned upstream of the single active output AudioSink
 * (`YinAudioSink` / `YangAudioSink`). Keeps the output stream and DSP pipeline continuously open
 * across transitions while keeping each deck's media clock completely independent.
 */
@UnstableApi
class YangCrossfadeBus internal constructor(
    private val sharedOutput: AudioSink,
    private val bufferedDurationUsProvider: () -> Long,
    private val nextRoomStore: NextRoomStore? = null,
    private val hapticEngine: YangHapticEngine? = null
) {
    private constructor(yinSink: YinAudioSink, nextRoomStore: NextRoomStore?, hapticEngine: YangHapticEngine?) : this(
        sharedOutput = yinSink,
        bufferedDurationUsProvider = { yinSink.bufferedDurationUs() },
        nextRoomStore = nextRoomStore,
        hapticEngine = hapticEngine
    )

    constructor(context: Context) : this(
        yinSink = YinAudioSink(context),
        nextRoomStore = NextRoomStore.get(context),
        hapticEngine = YangHapticEngine(context)
    )

    internal val sinkLock = Any()
    private val ringLock = Any()

    // Interleaved stereo float ring buffer holding decoded PCM from the incoming deck.
    private val incomingRing = FloatArray(INCOMING_RING_FRAMES * 2)
    private var ringReadPos = 0
    private var ringWritePos = 0
    private var ringCount = 0

    @Volatile private var incomingRate = 48000
    private var resamplePhase = 0.0
    private var hasCurFrame = false
    private var curL = 0f
    private var curR = 0f
    private var hasNextFrame = false
    private var nextL = 0f
    private var nextR = 0f

    // Shared output format/state (guarded by sinkLock).
    private var outputRate = 0
    private var outputChannels = 0
    private var outputEncoding = 0
    private var outputConfigured = false
    private var outputPlaying = false
    private var outputVolume = 1f
    private var busPtsFrames = 0L

    private val nextRoomProcessor = NextRoomProcessor()
    private var lastNextRoomEnabled = false

    // Mochy Crossmix per-deck float DSP (allocated only during an active transition).
    private val outDsp = CrossmixDeckDsp()
    private val inDsp = CrossmixDeckDsp()
    private val outParams = FxParams()
    private val inParams = FxParams()
    private val rawOutL = FloatArray(CrossmixDeckDsp.BLOCK_FRAMES)
    private val rawOutR = FloatArray(CrossmixDeckDsp.BLOCK_FRAMES)
    private val rawInL = FloatArray(CrossmixDeckDsp.BLOCK_FRAMES)
    private val rawInR = FloatArray(CrossmixDeckDsp.BLOCK_FRAMES)
    private val fxOutL = FloatArray(CrossmixDeckDsp.BLOCK_FRAMES)
    private val fxOutR = FloatArray(CrossmixDeckDsp.BLOCK_FRAMES)
    private val fxInL = FloatArray(CrossmixDeckDsp.BLOCK_FRAMES)
    private val fxInR = FloatArray(CrossmixDeckDsp.BLOCK_FRAMES)

    // Solo transport move DSP (pause/resume effects reusing CrossmixDeckDsp).
    private val transportDsp = CrossmixDeckDsp()
    private val transportParams = FxParams()
    private val transportRawL = FloatArray(CrossmixDeckDsp.BLOCK_FRAMES)
    private val transportRawR = FloatArray(CrossmixDeckDsp.BLOCK_FRAMES)
    private val transportFxL = FloatArray(CrossmixDeckDsp.BLOCK_FRAMES)
    private val transportFxR = FloatArray(CrossmixDeckDsp.BLOCK_FRAMES)
    @Volatile private var transportEffect: TransportEffect? = null
    private var transportRole: CrossmixRole = CrossmixRole.Outgoing
    private var transportDurationMs: Float = 900f
    private var transportFrames: Long = 0L
    private var transportOnComplete: (() -> Unit)? = null

    @Volatile var crossmixScript: CrossmixBusScript? = null
        private set
    private var crossmixFrames: Long = 0L
    @Volatile var crossmixComplete: Boolean = false
        private set
    @Volatile var incomingPreWakeNeeded: Boolean = false
        private set
    @Volatile var incomingDropReached: Boolean = false
        private set

    private var driverDeck: BusDeckAudioSink? = null
    private var incomingDeck: BusDeckAudioSink? = null

    @Volatile var crossfadeActive: Boolean = false
        private set
    @Volatile private var targetOutGain = 0f
    @Volatile private var targetInGain = 1f
    private var smoothedOutGain = 0f
    private var smoothedInGain = 1f

    @Volatile var incomingHasAudio: Boolean = false
        private set
    @Volatile var outgoingEndedDuringFade: Boolean = false
        private set
    @Volatile var onOutgoingEnded: (() -> Unit)? = null

    fun createDeckSink(initialRole: DeckRole): BusDeckAudioSink {
        val sink = BusDeckAudioSink(this, initialRole)
        synchronized(sinkLock) {
            if (initialRole == DeckRole.SOLO_DRIVER) {
                driverDeck = sink
            }
        }
        return sink
    }

    fun beginCrossfade(outgoing: BusDeckAudioSink, incoming: BusDeckAudioSink) {
        synchronized(sinkLock) {
            cancelTransportMoveLocked()
            clearIncomingRingLocked()
            crossmixScript = null
            crossmixFrames = 0L
            crossmixComplete = false
            incomingPreWakeNeeded = false
            incomingDropReached = false
            incomingHasAudio = false
            outgoingEndedDuringFade = false
            driverDeck = outgoing
            outgoing.role = DeckRole.OUTGOING_DRIVER
            incomingDeck = incoming
            incoming.role = DeckRole.INCOMING_FEEDER
            crossfadeActive = true
            targetOutGain = 1f
            targetInGain = 0f
            smoothedOutGain = 1f
            smoothedInGain = 0f
        }
    }

    fun beginCrossmix(
        outgoing: BusDeckAudioSink,
        incoming: BusDeckAudioSink,
        script: CrossmixBusScript
    ) {
        synchronized(sinkLock) {
            cancelTransportMoveLocked()
            clearIncomingRingLocked()
            incomingHasAudio = false
            outgoingEndedDuringFade = false
            crossmixScript = script
            crossmixFrames = 0L
            crossmixComplete = false
            incomingPreWakeNeeded = !script.style.entersAtEnd
            incomingDropReached = !script.style.entersAtEnd
            driverDeck = outgoing
            outgoing.role = DeckRole.OUTGOING_DRIVER
            incomingDeck = incoming
            incoming.role = if (script.style.entersAtEnd) DeckRole.STANDBY else DeckRole.INCOMING_FEEDER
            crossfadeActive = true
            targetOutGain = 1f
            targetInGain = 1f
            smoothedOutGain = 1f
            smoothedInGain = 1f
            val rate = outputRate.coerceAtLeast(44_100)
            outDsp.ensure(rate)
            inDsp.ensure(rate)
            outDsp.clearState()
            inDsp.clearState()
        }
    }

    fun wakeIncomingForDrop(incoming: BusDeckAudioSink) {
        synchronized(sinkLock) {
            if (incomingDeck === incoming && incoming.role == DeckRole.STANDBY) {
                incoming.role = DeckRole.INCOMING_FEEDER
            }
        }
    }

    fun updateGains(outgoingGain: Float, incomingGain: Float) {
        targetOutGain = outgoingGain.coerceIn(0f, 1f)
        targetInGain = incomingGain.coerceIn(0f, 1f)
    }

    fun promoteIncomingToSolo(
        incoming: BusDeckAudioSink,
        outgoing: BusDeckAudioSink?,
        forceFullGain: Boolean = true
    ) {
        synchronized(sinkLock) {
            outgoing?.role = DeckRole.INACTIVE
            driverDeck = incoming
            incomingDeck = null
            crossfadeActive = false
            incoming.role = DeckRole.SOLO_DRIVER

            targetOutGain = 0f
            smoothedOutGain = 0f
            if (forceFullGain) {
                targetInGain = 1f
                if (smoothedInGain >= 0.995f) smoothedInGain = 1f
            }

            val inFmt = incoming.configuredFormat
            if (inFmt != null) {
                val formatMatches = outputConfigured &&
                    outputRate == inFmt.sampleRate &&
                    outputChannels == inFmt.channelCount &&
                    outputEncoding == inFmt.pcmEncoding
                if (!formatMatches) {
                    sharedOutput.flush()
                    outputPlaying = false
                    nextRoomProcessor.reset()
                    outputConfigured = false
                    busPtsFrames = 0L
                    configureSharedOutputLocked(inFmt, incoming.outputChannelMap)
                }

                // Drain every frame already queued in incomingRing into incoming.handoffBuffer
                // at incoming's native sample rate so zero decoded audio is lost on handoff.
                drainIncomingRingToHandoffLocked(incoming, inFmt)

                incoming.rebindSharedListener()
                if (incoming.playing && !outputPlaying) {
                    sharedOutput.play()
                    outputPlaying = true
                }
            } else {
                clearIncomingRingLocked()
            }
            incomingHasAudio = false
            crossmixScript = null
            crossmixFrames = 0L
            crossmixComplete = false
            incomingPreWakeNeeded = false
            incomingDropReached = false
            outDsp.release()
            inDsp.release()
        }
    }

    fun abortToOutgoingSolo(outgoing: BusDeckAudioSink, incoming: BusDeckAudioSink?) {
        synchronized(sinkLock) {
            incoming?.role = DeckRole.INACTIVE
            incomingDeck = null
            driverDeck = outgoing
            outgoing.role = DeckRole.SOLO_DRIVER
            crossfadeActive = false
            targetOutGain = 0f
            smoothedInGain = smoothedOutGain.coerceIn(0f, 1f)
            smoothedOutGain = 0f
            targetInGain = 1f
            incomingHasAudio = false
            outgoingEndedDuringFade = false
            crossmixScript = null
            crossmixFrames = 0L
            crossmixComplete = false
            incomingPreWakeNeeded = false
            incomingDropReached = false
            outDsp.release()
            inDsp.release()
            clearIncomingRingLocked()
        }
    }

    fun setMasterVolume(volume: Float) {
        synchronized(sinkLock) {
            outputVolume = volume.coerceIn(0f, 1f)
            sharedOutput.setVolume(outputVolume)
        }
    }

    fun pauseSharedOutput() {
        synchronized(sinkLock) {
            sharedOutput.pause()
            outputPlaying = false
        }
    }

    fun beginTransportMove(
        effect: TransportEffect,
        role: CrossmixRole,
        durationMs: Int,
        onComplete: (() -> Unit)? = null
    ) {
        if (effect == TransportEffect.OFF) {
            cancelTransportMove()
            onComplete?.invoke()
            return
        }
        synchronized(sinkLock) {
            val safeRate = outputRate.coerceAtLeast(44_100)
            transportDsp.ensure(safeRate)
            transportDsp.clearState()
            transportEffect = effect
            transportRole = role
            transportDurationMs = durationMs.coerceIn(CrossfadeConfig.MIN_TRANSPORT_MS, CrossfadeConfig.MAX_TRANSPORT_MS).toFloat()
            transportFrames = 0L
            transportOnComplete = onComplete
        }
    }

    fun cancelTransportMove() {
        synchronized(sinkLock) {
            cancelTransportMoveLocked()
        }
    }

    private fun cancelTransportMoveLocked() {
        if (transportEffect != null || transportOnComplete != null) {
            transportEffect = null
            transportOnComplete = null
            transportFrames = 0L
            transportDsp.release()
        }
    }

    fun hasActiveTransportMove(): Boolean = transportEffect != null

    internal fun processTransportMoveLocked(
        src: ByteBuffer,
        dst: ByteBuffer,
        sampleRate: Int,
        channels: Int,
        pcmEncoding: Int
    ): (() -> Unit)? {
        val effect = transportEffect ?: return null
        val bytesPerSample = YangCrossfadeMixer.sampleBytes(pcmEncoding)
        val frameBytes = channels * bytesPerSample
        val frames = src.remaining() / frameBytes
        if (frames <= 0) {
            dst.clear()
            dst.limit(0)
            return null
        }

        val safeRate = sampleRate.coerceAtLeast(8000)
        transportDsp.ensure(safeRate)
        val totalFrames = (safeRate.toLong() * transportDurationMs.toLong() / 1000L).coerceAtLeast(1L)
        val dup = src.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        dst.order(ByteOrder.LITTLE_ENDIAN)
        dst.clear()

        var processed = 0
        var completed = false
        while (processed < frames) {
            val block = min(CrossmixDeckDsp.BLOCK_FRAMES, frames - processed)
            val progress = (transportFrames.toFloat() / totalFrames.toFloat()).coerceIn(0f, 1f)
            effect.evaluate(transportRole, progress, transportDurationMs, transportParams)

            for (i in 0 until block) {
                var l = 0f
                var r = 0f
                for (ch in 0 until channels) {
                    val s = YangCrossfadeMixer.readSample(dup, pcmEncoding)
                    if (ch == 0) l = s
                    if (ch == 1) r = s
                }
                if (channels == 1) r = l
                transportRawL[i] = l
                transportRawR[i] = r
            }

            val beat = progress * 4f
            transportDsp.processBlock(
                transportRawL, transportRawR, transportFxL, transportFxR, block, transportParams, beat, 500.0, 500.0
            )

            for (i in 0 until block) {
                val outL = CrossmixDeckDsp.softLimit(transportFxL[i])
                val outR = CrossmixDeckDsp.softLimit(transportFxR[i])
                for (ch in 0 until channels) {
                    val sample = when (ch) {
                        0 -> outL
                        1 -> outR
                        else -> 0f
                    }
                    YangCrossfadeMixer.writeSample(dst, pcmEncoding, sample)
                }
            }

            transportFrames += block
            processed += block
            if (transportFrames >= totalFrames) {
                completed = true
            }
        }

        src.position(src.position() + frames * frameBytes)
        dst.flip()

        if (completed) {
            val cb = transportOnComplete
            transportEffect = null
            transportOnComplete = null
            transportFrames = 0L
            transportDsp.release()
            return cb
        }
        return null
    }

    fun release() {
        synchronized(sinkLock) {
            cancelTransportMoveLocked()
            clearIncomingRingLocked()
            crossmixScript = null
            crossmixFrames = 0L
            crossmixComplete = false
            incomingPreWakeNeeded = false
            incomingDropReached = false
            outDsp.release()
            inDsp.release()
            outputConfigured = false
            outputPlaying = false
            driverDeck = null
            incomingDeck = null
            sharedOutput.release()
        }
    }

    internal fun outputSupportsFormat(format: Format): Boolean = synchronized(sinkLock) {
        sharedOutput.supportsFormat(format)
    }

    internal fun outputFormatSupport(format: Format): Int = synchronized(sinkLock) {
        sharedOutput.getFormatSupport(format)
    }

    internal fun outputBufferedUs(): Long = synchronized(sinkLock) {
        bufferedDurationUsProvider().coerceIn(0L, 2_000_000L)
    }

    internal fun setSharedListener(listener: AudioSink.Listener) {
        synchronized(sinkLock) {
            sharedOutput.setListener(listener)
        }
    }

    internal fun setSharedAudioAttributes(attrs: AudioAttributes) {
        synchronized(sinkLock) {
            sharedOutput.setAudioAttributes(attrs)
        }
    }

    internal fun setSharedAudioSessionId(sessionId: Int) {
        synchronized(sinkLock) {
            sharedOutput.setAudioSessionId(sessionId)
        }
    }

    internal fun setSharedAuxEffectInfo(info: AuxEffectInfo) {
        synchronized(sinkLock) {
            sharedOutput.setAuxEffectInfo(info)
        }
    }

    internal fun setSharedPreferredDevice(device: AudioDeviceInfo?) {
        synchronized(sinkLock) {
            sharedOutput.setPreferredDevice(device)
        }
    }

    internal fun configureSharedOutputLocked(format: Format, outputChannelsMap: IntArray?) {
        sharedOutput.configure(format, 0, outputChannelsMap)
        sharedOutput.setVolume(outputVolume)
        outputRate = format.sampleRate.coerceAtLeast(8000)
        outputChannels = format.channelCount.coerceAtLeast(1)
        outputEncoding = format.pcmEncoding
        outputConfigured = true
    }

    internal fun ensureSharedOutputLocked(deck: BusDeckAudioSink, format: Format) {
        val matches = outputConfigured &&
            outputRate == format.sampleRate &&
            outputChannels == format.channelCount &&
            outputEncoding == format.pcmEncoding
        if (!matches) {
            nextRoomProcessor.reset()
            busPtsFrames = 0L
            configureSharedOutputLocked(format, deck.outputChannelMap)
        }
        if (deck.playing && !outputPlaying) {
            sharedOutput.play()
            outputPlaying = true
        }
    }

    internal fun playSharedOutputLocked() {
        if (!outputPlaying) {
            sharedOutput.play()
            outputPlaying = true
        }
    }

    internal fun pauseSharedOutputLocked() {
        if (outputPlaying) {
            sharedOutput.pause()
            outputPlaying = false
        }
    }

    internal fun flushSharedOutputLocked() {
        nextRoomProcessor.reset()
        busPtsFrames = 0L
        outputPlaying = false
        sharedOutput.flush()
    }

    internal fun writeToSharedOutputLocked(
        buffer: ByteBuffer,
        rate: Int,
        frameBytes: Int,
        encodedAccessUnitCount: Int
    ): Boolean {
        if (!buffer.hasRemaining()) return true
        hapticEngine?.inspect(buffer, outputChannels, outputEncoding)
        val safeRate = rate.coerceAtLeast(8000)
        val ptsUs = busPtsFrames * 1_000_000L / safeRate
        val startPos = buffer.position()
        val consumed = sharedOutput.handleBuffer(buffer, ptsUs, encodedAccessUnitCount)
        val writtenBytes = (buffer.position() - startPos).coerceAtLeast(0)
        if (frameBytes > 0) {
            busPtsFrames += writtenBytes / frameBytes
        }
        return consumed
    }

    internal fun sendSharedEndOfStreamLocked() {
        sharedOutput.playToEndOfStream()
    }

    internal fun sharedHasPendingDataLocked(): Boolean = sharedOutput.hasPendingData()

    internal fun sharedIsEndedLocked(): Boolean = sharedOutput.isEnded

    internal fun notifyOutgoingEnded() {
        outgoingEndedDuringFade = true
        onOutgoingEnded?.invoke()
    }

    internal fun nextRoomConfig(): NextRoomConfig? = nextRoomStore?.current()

    internal fun processNextRoomLocked(
        src: ByteBuffer,
        dst: ByteBuffer,
        rate: Int,
        channels: Int,
        encoding: Int,
        intensity: Float
    ) {
        if (!lastNextRoomEnabled) {
            lastNextRoomEnabled = true
            nextRoomProcessor.reset()
        }
        nextRoomProcessor.processPcm(src, dst, rate, channels, encoding, intensity)
    }

    internal fun notifyNextRoomDisabledLocked() {
        if (lastNextRoomEnabled) {
            lastNextRoomEnabled = false
            nextRoomProcessor.reset()
        }
    }

    internal fun needsSoloGainRamp(): Boolean =
        abs(targetInGain - smoothedInGain) > GAIN_EPSILON || smoothedInGain < 1f - GAIN_EPSILON

    internal fun offerIncomingPcm(
        buffer: ByteBuffer,
        sampleRate: Int,
        channels: Int,
        pcmEncoding: Int
    ): Boolean {
        val bytesPerSample = YangCrossfadeMixer.sampleBytes(pcmEncoding)
        val frameBytes = channels * bytesPerSample
        if (frameBytes <= 0 || !buffer.hasRemaining()) return true
        val frames = buffer.remaining() / frameBytes
        if (frames <= 0) return true

        val safeRate = sampleRate.coerceIn(8000, 384000)
        incomingRate = safeRate
        val softCap = min(INCOMING_RING_FRAMES - 1024, (safeRate * 0.25).toInt()).coerceAtLeast(1024)

        synchronized(ringLock) {
            if (ringCount + frames > softCap) return false
            val dup = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until frames) {
                var l = 0f
                var r = 0f
                for (ch in 0 until channels) {
                    val sample = YangCrossfadeMixer.readSample(dup, pcmEncoding)
                    if (ch == 0) l = sample
                    if (ch == 1) r = sample
                }
                if (channels == 1) r = l

                val idx = ringWritePos * 2
                incomingRing[idx] = l
                incomingRing[idx + 1] = r
                ringWritePos = (ringWritePos + 1) % INCOMING_RING_FRAMES
            }
            ringCount += frames
        }
        buffer.position(buffer.position() + frames * frameBytes)
        incomingHasAudio = true
        return true
    }

    internal fun incomingBufferedFrames(): Int = synchronized(ringLock) {
        ringCount + (if (hasCurFrame) 1 else 0) + (if (hasNextFrame) 1 else 0)
    }

    internal fun incomingBufferedUs(): Long {
        val frames = incomingBufferedFrames()
        val rate = incomingRate.coerceAtLeast(8000)
        return frames * 1_000_000L / rate
    }

    internal fun clearIncomingRing() {
        synchronized(ringLock) {
            clearIncomingRingLocked()
        }
    }

    private fun clearIncomingRingLocked() {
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

    internal fun mixIncomingIntoDriver(
        src: ByteBuffer,
        dst: ByteBuffer,
        sampleRate: Int,
        channels: Int,
        pcmEncoding: Int
    ): Int {
        val bytesPerSample = YangCrossfadeMixer.sampleBytes(pcmEncoding)
        val frameBytes = channels * bytesPerSample
        val frames = src.remaining() / frameBytes
        if (frames <= 0) {
            dst.clear()
            dst.limit(0)
            return 0
        }

        val safeRate = sampleRate.coerceAtLeast(8000)
        val script = crossmixScript
        if (script != null) {
            return mixCrossmixIntoDriver(src, dst, safeRate, channels, pcmEncoding, frames, frameBytes, script)
        }

        val coeff = smoothingCoeff(safeRate)
        val tOut = targetOutGain
        val tIn = targetInGain
        val step = incomingRate.toDouble() / safeRate.toDouble()

        val dup = src.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        dst.order(ByteOrder.LITTLE_ENDIAN)
        dst.clear()

        synchronized(ringLock) {
            for (i in 0 until frames) {
                smoothedOutGain = smoothToward(smoothedOutGain, tOut, coeff)
                smoothedInGain = smoothToward(smoothedInGain, tIn, coeff)
                val gOut = smoothedOutGain
                val gIn = smoothedInGain

                val (il, ir) = nextResampledStereoLocked(step)
                val addL = il * gIn
                val addR = ir * gIn

                for (ch in 0 until channels) {
                    val outSample = YangCrossfadeMixer.readSample(dup, pcmEncoding)
                    val inAdd = when (ch) {
                        0 -> addL
                        1 -> addR
                        else -> 0f
                    }
                    val mixed = (outSample * gOut + inAdd).coerceIn(-1f, 1f)
                    YangCrossfadeMixer.writeSample(dst, pcmEncoding, mixed)
                }
            }
        }

        src.position(src.position() + frames * frameBytes)
        dst.flip()
        return frames
    }

    private fun mixCrossmixIntoDriver(
        src: ByteBuffer,
        dst: ByteBuffer,
        safeRate: Int,
        channels: Int,
        pcmEncoding: Int,
        frames: Int,
        frameBytes: Int,
        script: CrossmixBusScript
    ): Int {
        outDsp.ensure(safeRate)
        inDsp.ensure(safeRate)

        val dup = src.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        dst.order(ByteOrder.LITTLE_ENDIAN)
        dst.clear()

        // For overlapping blend styles, keep outgoing untouched at full scale until incoming decodes its first PCM frame.
        if (!script.style.entersAtEnd && !incomingHasAudio) {
            for (i in 0 until frames * channels) {
                YangCrossfadeMixer.writeSample(dst, pcmEncoding, YangCrossfadeMixer.readSample(dup, pcmEncoding))
            }
            src.position(src.position() + frames * frameBytes)
            dst.flip()
            return frames
        }

        val beatMsSafe = script.beatMs.coerceAtLeast(150.0)
        val baseStep = incomingRate.toDouble() / safeRate.toDouble()
        var processed = 0
        synchronized(ringLock) {
            while (processed < frames) {
                val block = min(CrossmixDeckDsp.BLOCK_FRAMES, frames - processed)
                val beat = (crossmixFrames * 1_000.0 / (safeRate.toDouble() * beatMsSafe)).toFloat()

                if (script.style.entersAtEnd) {
                    if (beat >= script.lengthBeats - 0.45f) {
                        incomingPreWakeNeeded = true
                    }
                    if (beat >= script.lengthBeats) {
                        incomingDropReached = true
                    }
                }

                script.style.evaluate(
                    CrossmixRole.Outgoing, beat, script.lengthBeats, script.swapBeat, script.variation, outParams
                )
                script.style.evaluate(
                    CrossmixRole.Incoming, beat, script.lengthBeats, script.swapBeat, script.variation, inParams
                )
                if (script.yieldAmount > 0f) {
                    script.style.yieldVocals(
                        CrossmixRole.Outgoing, beat, script.lengthBeats, script.swapBeat, script.yieldAmount, outParams
                    )
                    script.style.yieldVocals(
                        CrossmixRole.Incoming, beat, script.lengthBeats, script.swapBeat, script.yieldAmount, inParams
                    )
                }
                val hr = headroom(outParams.gain, inParams.gain)
                outParams.gain *= hr
                inParams.gain *= hr

                val curInSpeed = if (script.inSpeed != 1f && !script.style.entersAtEnd) {
                    val relax = ((beat - script.swapBeat) / (script.lengthBeats - script.swapBeat).coerceAtLeast(1f)).coerceIn(0f, 1f)
                    script.inSpeed + (1f - script.inSpeed) * relax
                } else {
                    1f
                }
                val pullIncoming = !script.style.entersAtEnd || beat >= script.lengthBeats
                val step = baseStep * curInSpeed

                for (i in 0 until block) {
                    var ol = 0f
                    var or = 0f
                    for (ch in 0 until channels) {
                        val s = YangCrossfadeMixer.readSample(dup, pcmEncoding)
                        if (ch == 0) ol = s
                        if (ch == 1) or = s
                    }
                    if (channels == 1) or = ol
                    rawOutL[i] = ol
                    rawOutR[i] = or

                    if (pullIncoming) {
                        val (il, ir) = nextResampledStereoLocked(step)
                        rawInL[i] = il
                        rawInR[i] = ir
                    } else {
                        rawInL[i] = 0f
                        rawInR[i] = 0f
                    }
                }

                outDsp.processBlock(rawOutL, rawOutR, fxOutL, fxOutR, block, outParams, beat, beatMsSafe, beatMsSafe)
                inDsp.processBlock(rawInL, rawInR, fxInL, fxInR, block, inParams, beat, script.inMusicalBeatMs, beatMsSafe)

                for (i in 0 until block) {
                    val mixedL = CrossmixDeckDsp.softLimit(fxOutL[i] + fxInL[i])
                    val mixedR = CrossmixDeckDsp.softLimit(fxOutR[i] + fxInR[i])
                    for (ch in 0 until channels) {
                        val sample = when (ch) {
                            0 -> mixedL
                            1 -> mixedR
                            else -> 0f
                        }
                        YangCrossfadeMixer.writeSample(dst, pcmEncoding, sample)
                    }
                }

                crossmixFrames += block
                processed += block

                val endBeat = script.lengthBeats + script.tailBeats
                val afterBeat = (crossmixFrames * 1_000.0 / (safeRate.toDouble() * beatMsSafe)).toFloat()
                if (script.style.entersAtEnd) {
                    if (afterBeat >= script.lengthBeats - 0.45f) {
                        incomingPreWakeNeeded = true
                    }
                    if (afterBeat >= script.lengthBeats) {
                        incomingDropReached = true
                    }
                }
                if (afterBeat >= endBeat ||
                    (afterBeat >= script.lengthBeats + 0.5f && outDsp.tailsQuiet() && (!script.style.entersAtEnd || incomingHasAudio))
                ) {
                    crossmixComplete = true
                }
            }
        }

        src.position(src.position() + frames * frameBytes)
        dst.flip()
        return frames
    }

    internal fun applySoloGain(
        src: ByteBuffer,
        dst: ByteBuffer,
        sampleRate: Int,
        channels: Int,
        pcmEncoding: Int
    ): Int {
        val bytesPerSample = YangCrossfadeMixer.sampleBytes(pcmEncoding)
        val frameBytes = channels * bytesPerSample
        val frames = src.remaining() / frameBytes
        if (frames <= 0) {
            dst.clear()
            dst.limit(0)
            return 0
        }
        val coeff = smoothingCoeff(sampleRate.coerceAtLeast(8000))
        val tIn = targetInGain

        val dup = src.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        dst.order(ByteOrder.LITTLE_ENDIAN)
        dst.clear()

        for (i in 0 until frames) {
            smoothedInGain = smoothToward(smoothedInGain, tIn, coeff)
            val gIn = smoothedInGain
            for (ch in 0 until channels) {
                val sample = YangCrossfadeMixer.readSample(dup, pcmEncoding)
                YangCrossfadeMixer.writeSample(dst, pcmEncoding, (sample * gIn).coerceIn(-1f, 1f))
            }
        }

        src.position(src.position() + frames * frameBytes)
        dst.flip()
        return frames
    }

    private fun drainIncomingRingToHandoffLocked(incoming: BusDeckAudioSink, inFmt: Format) {
        val channels = inFmt.channelCount.coerceAtLeast(1)
        val encoding = inFmt.pcmEncoding
        val bytesPerSample = YangCrossfadeMixer.sampleBytes(encoding)
        val frameBytes = channels * bytesPerSample
        val safeRate = inFmt.sampleRate.coerceAtLeast(8000)
        if (frameBytes <= 0) {
            clearIncomingRingLocked()
            return
        }

        val coeff = smoothingCoeff(safeRate)
        val tIn = targetInGain

        synchronized(ringLock) {
            val totalFrames = ringCount + (if (hasCurFrame) 1 else 0) + (if (hasNextFrame) 1 else 0)
            if (totalFrames <= 0) {
                incoming.handoffBuffer.clear()
                incoming.handoffBuffer.limit(0)
                clearIncomingRingLocked()
                return
            }

            val needed = totalFrames * frameBytes
            if (incoming.handoffBuffer.capacity() < needed) {
                incoming.handoffBuffer = ByteBuffer.allocateDirect(max(needed, 64 * 1024))
                    .order(ByteOrder.LITTLE_ENDIAN)
            }
            val dst = incoming.handoffBuffer
            dst.order(ByteOrder.LITTLE_ENDIAN)
            dst.clear()

            if (hasCurFrame) {
                smoothedInGain = smoothToward(smoothedInGain, tIn, coeff)
                writeStereoFrame(dst, curL * smoothedInGain, curR * smoothedInGain, channels, encoding)
            }
            if (hasNextFrame) {
                smoothedInGain = smoothToward(smoothedInGain, tIn, coeff)
                writeStereoFrame(dst, nextL * smoothedInGain, nextR * smoothedInGain, channels, encoding)
            }
            while (ringCount > 0) {
                val idx = ringReadPos * 2
                val l = incomingRing[idx]
                val r = incomingRing[idx + 1]
                ringReadPos = (ringReadPos + 1) % INCOMING_RING_FRAMES
                ringCount--
                smoothedInGain = smoothToward(smoothedInGain, tIn, coeff)
                writeStereoFrame(dst, l * smoothedInGain, r * smoothedInGain, channels, encoding)
            }
            dst.flip()
            clearIncomingRingLocked()
        }
    }

    private fun writeStereoFrame(dst: ByteBuffer, l: Float, r: Float, channels: Int, encoding: Int) {
        for (ch in 0 until channels) {
            val sample = when (ch) {
                0 -> l
                1 -> r
                else -> 0f
            }
            YangCrossfadeMixer.writeSample(dst, encoding, sample.coerceIn(-1f, 1f))
        }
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
        val l = incomingRing[idx]
        val r = incomingRing[idx + 1]
        ringReadPos = (ringReadPos + 1) % INCOMING_RING_FRAMES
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

    private fun smoothingCoeff(sampleRate: Int): Float =
        (1.0 - exp(-1.0 / (SMOOTH_TIME_SEC * sampleRate.coerceAtLeast(8000)))).toFloat()

    private fun smoothToward(current: Float, target: Float, coeff: Float): Float {
        val diff = target - current
        if (abs(diff) <= GAIN_EPSILON) return target
        return current + diff * coeff
    }

    companion object {
        private const val INCOMING_RING_FRAMES = 65536
        private const val SMOOTH_TIME_SEC = 0.012
        private const val GAIN_EPSILON = 1e-4f
    }
}

/**
 * Per-deck AudioSink attached to a shared `YangCrossfadeBus`. Each deck tracks its own format,
 * anchor PTS, submitted frame count, and monotonic reported clock independently.
 */
@UnstableApi
class BusDeckAudioSink internal constructor(
    private val bus: YangCrossfadeBus,
    initialRole: DeckRole
) : AudioSink {

    @Volatile var role: DeckRole = initialRole
        internal set
    @Volatile var configuredFormat: Format? = null
        private set
    @Volatile var configured: Boolean = false
        private set
    @Volatile var playing: Boolean = false
        private set
    @Volatile var ended: Boolean = false
        private set
    internal var outputChannelMap: IntArray? = null
        private set

    private var listener: AudioSink.Listener? = null
    private var audioAttributes = AudioAttributes.DEFAULT
    private var playbackParameters = PlaybackParameters.DEFAULT
    private var skipSilence = false
    private var sharedOutputEosSent = false

    private var anchorPtsUs = C.TIME_UNSET
    private var submittedFrames = 0L
    private var lastReportedPosUs = C.TIME_UNSET

    internal var handoffBuffer: ByteBuffer = ByteBuffer.allocateDirect(64 * 1024).order(ByteOrder.LITTLE_ENDIAN).apply { limit(0) }
    private var pendingOut: ByteBuffer = ByteBuffer.allocateDirect(64 * 1024).order(ByteOrder.LITTLE_ENDIAN).apply { limit(0) }
    private var stageOut: ByteBuffer = ByteBuffer.allocateDirect(64 * 1024).order(ByteOrder.LITTLE_ENDIAN).apply { limit(0) }

    override fun setListener(listener: AudioSink.Listener) {
        this.listener = listener
        if (role == DeckRole.SOLO_DRIVER || role == DeckRole.OUTGOING_DRIVER) {
            bus.setSharedListener(listener)
        }
    }

    internal fun rebindSharedListener() {
        listener?.let { bus.setSharedListener(it) }
    }

    override fun supportsFormat(format: Format): Boolean = bus.outputSupportsFormat(format)

    override fun getFormatSupport(format: Format): Int = bus.outputFormatSupport(format)

    override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
        if (inputFormat.sampleMimeType != MimeTypes.AUDIO_RAW ||
            inputFormat.channelCount !in 1..8 ||
            YangCrossfadeMixer.sampleBytes(inputFormat.pcmEncoding) <= 0
        ) {
            throw AudioSink.ConfigurationException("PCM no compatible con el bus Yang", inputFormat)
        }
        configuredFormat = inputFormat
        outputChannelMap = outputChannels?.copyOf()
        configured = true
        ended = false
        sharedOutputEosSent = false
        if (role == DeckRole.SOLO_DRIVER) {
            synchronized(bus.sinkLock) {
                bus.ensureSharedOutputLocked(this, inputFormat)
            }
        }
    }

    override fun play() {
        playing = true
        if (role == DeckRole.SOLO_DRIVER || role == DeckRole.OUTGOING_DRIVER) {
            synchronized(bus.sinkLock) {
                bus.playSharedOutputLocked()
            }
        }
    }

    override fun pause() {
        playing = false
        if (role == DeckRole.SOLO_DRIVER) {
            synchronized(bus.sinkLock) {
                bus.pauseSharedOutputLocked()
            }
        }
    }

    override fun handleBuffer(
        buffer: ByteBuffer,
        presentationTimeUs: Long,
        encodedAccessUnitCount: Int
    ): Boolean {
        val currentRole = role
        when (currentRole) {
            DeckRole.INACTIVE -> {
                buffer.position(buffer.limit())
                return true
            }
            DeckRole.STANDBY -> {
                // Hold the first decoded frame ready until beginCrossfade switches this deck to INCOMING_FEEDER.
                return false
            }
            DeckRole.INCOMING_FEEDER -> {
                val fmt = configuredFormat ?: return false
                if (!buffer.hasRemaining()) return true
                val frameBytes = fmt.channelCount * YangCrossfadeMixer.sampleBytes(fmt.pcmEncoding)
                if (frameBytes <= 0) return true
                val frames = buffer.remaining() / frameBytes
                if (frames <= 0) return true
                if (anchorPtsUs == C.TIME_UNSET) anchorPtsUs = presentationTimeUs
                if (!bus.offerIncomingPcm(buffer, fmt.sampleRate, fmt.channelCount, fmt.pcmEncoding)) {
                    return false
                }
                submittedFrames += frames
                return true
            }
            DeckRole.OUTGOING_DRIVER -> {
                val fmt = configuredFormat ?: return false
                val frameBytes = fmt.channelCount * YangCrossfadeMixer.sampleBytes(fmt.pcmEncoding)
                if (frameBytes <= 0) return true
                synchronized(bus.sinkLock) {
                    if (role != DeckRole.OUTGOING_DRIVER) {
                        buffer.position(buffer.limit())
                        return true
                    }
                    bus.ensureSharedOutputLocked(this, fmt)
                    if (pendingOut.hasRemaining()) {
                        bus.writeToSharedOutputLocked(pendingOut, fmt.sampleRate, frameBytes, 1)
                        if (pendingOut.hasRemaining()) return false
                    }
                    if (!buffer.hasRemaining()) return true
                    val frames = buffer.remaining() / frameBytes
                    if (frames <= 0) return true
                    if (anchorPtsUs == C.TIME_UNSET) anchorPtsUs = presentationTimeUs

                    val needed = buffer.remaining()
                    ensurePendingCapacity(needed)
                    val nr = bus.nextRoomConfig()
                    if (nr?.enabled == true) {
                        ensureStageCapacity(needed)
                        bus.mixIncomingIntoDriver(buffer, stageOut, fmt.sampleRate, fmt.channelCount, fmt.pcmEncoding)
                        bus.processNextRoomLocked(stageOut, pendingOut, fmt.sampleRate, fmt.channelCount, fmt.pcmEncoding, nr.intensity)
                    } else {
                        bus.notifyNextRoomDisabledLocked()
                        bus.mixIncomingIntoDriver(buffer, pendingOut, fmt.sampleRate, fmt.channelCount, fmt.pcmEncoding)
                    }
                    submittedFrames += frames
                    bus.writeToSharedOutputLocked(pendingOut, fmt.sampleRate, frameBytes, 1)
                    return true
                }
            }
            DeckRole.SOLO_DRIVER -> {
                val fmt = configuredFormat ?: return false
                val frameBytes = fmt.channelCount * YangCrossfadeMixer.sampleBytes(fmt.pcmEncoding)
                if (frameBytes <= 0) return true
                var completionCallback: (() -> Unit)? = null
                val result = synchronized(bus.sinkLock) {
                    if (role != DeckRole.SOLO_DRIVER) {
                        return handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
                    }
                    bus.ensureSharedOutputLocked(this, fmt)

                    val nr = bus.nextRoomConfig()
                    val nrOn = nr?.enabled == true
                    if (!drainHandoffLocked(fmt, frameBytes, nrOn, nr?.intensity ?: 0f)) {
                        return false
                    }
                    if (pendingOut.hasRemaining()) {
                        bus.writeToSharedOutputLocked(pendingOut, fmt.sampleRate, frameBytes, 1)
                        if (pendingOut.hasRemaining()) return false
                    }
                    if (!buffer.hasRemaining()) return true
                    val frames = buffer.remaining() / frameBytes
                    if (frames <= 0) return true
                    if (anchorPtsUs == C.TIME_UNSET) anchorPtsUs = presentationTimeUs

                    val transportActive = bus.hasActiveTransportMove()
                    if (transportActive || nrOn || bus.needsSoloGainRamp()) {
                        val needed = buffer.remaining()
                        ensurePendingCapacity(needed)
                        if (transportActive) {
                            if (nrOn || bus.needsSoloGainRamp()) {
                                ensureStageCapacity(needed)
                                completionCallback = bus.processTransportMoveLocked(buffer, stageOut, fmt.sampleRate, fmt.channelCount, fmt.pcmEncoding)
                                if (nrOn) {
                                    bus.processNextRoomLocked(stageOut, pendingOut, fmt.sampleRate, fmt.channelCount, fmt.pcmEncoding, nr!!.intensity)
                                } else {
                                    bus.notifyNextRoomDisabledLocked()
                                    bus.applySoloGain(stageOut, pendingOut, fmt.sampleRate, fmt.channelCount, fmt.pcmEncoding)
                                }
                            } else {
                                bus.notifyNextRoomDisabledLocked()
                                completionCallback = bus.processTransportMoveLocked(buffer, pendingOut, fmt.sampleRate, fmt.channelCount, fmt.pcmEncoding)
                            }
                        } else if (nrOn && bus.needsSoloGainRamp()) {
                            ensureStageCapacity(needed)
                            bus.applySoloGain(buffer, stageOut, fmt.sampleRate, fmt.channelCount, fmt.pcmEncoding)
                            bus.processNextRoomLocked(stageOut, pendingOut, fmt.sampleRate, fmt.channelCount, fmt.pcmEncoding, nr!!.intensity)
                        } else if (nrOn) {
                            bus.processNextRoomLocked(buffer, pendingOut, fmt.sampleRate, fmt.channelCount, fmt.pcmEncoding, nr!!.intensity)
                        } else {
                            bus.notifyNextRoomDisabledLocked()
                            bus.applySoloGain(buffer, pendingOut, fmt.sampleRate, fmt.channelCount, fmt.pcmEncoding)
                        }
                        submittedFrames += frames
                        bus.writeToSharedOutputLocked(pendingOut, fmt.sampleRate, frameBytes, 1)
                        true
                    } else {
                        bus.notifyNextRoomDisabledLocked()
                        val startPos = buffer.position()
                        val consumed = bus.writeToSharedOutputLocked(buffer, fmt.sampleRate, frameBytes, encodedAccessUnitCount)
                        val writtenFrames = ((buffer.position() - startPos).coerceAtLeast(0)) / frameBytes
                        submittedFrames += writtenFrames
                        consumed
                    }
                }
                completionCallback?.invoke()
                return result
            }
        }
    }

    private fun drainHandoffLocked(
        fmt: Format,
        frameBytes: Int,
        nrOn: Boolean,
        nrIntensity: Float
    ): Boolean {
        if (!handoffBuffer.hasRemaining()) return true
        if (pendingOut.hasRemaining()) {
            bus.writeToSharedOutputLocked(pendingOut, fmt.sampleRate, frameBytes, 1)
            if (pendingOut.hasRemaining()) return false
        }
        if (nrOn) {
            ensurePendingCapacity(handoffBuffer.remaining())
            bus.processNextRoomLocked(handoffBuffer, pendingOut, fmt.sampleRate, fmt.channelCount, fmt.pcmEncoding, nrIntensity)
            bus.writeToSharedOutputLocked(pendingOut, fmt.sampleRate, frameBytes, 1)
            return !handoffBuffer.hasRemaining() && !pendingOut.hasRemaining()
        } else {
            bus.notifyNextRoomDisabledLocked()
            bus.writeToSharedOutputLocked(handoffBuffer, fmt.sampleRate, frameBytes, 1)
            return !handoffBuffer.hasRemaining()
        }
    }

    override fun playToEndOfStream() {
        ended = true
        when (role) {
            DeckRole.OUTGOING_DRIVER -> bus.notifyOutgoingEnded()
            DeckRole.SOLO_DRIVER -> {
                synchronized(bus.sinkLock) {
                    val fmt = configuredFormat
                    if (fmt != null) {
                        val frameBytes = (fmt.channelCount * YangCrossfadeMixer.sampleBytes(fmt.pcmEncoding)).coerceAtLeast(1)
                        val nr = bus.nextRoomConfig()
                        drainHandoffLocked(fmt, frameBytes, nr?.enabled == true, nr?.intensity ?: 0f)
                        if (pendingOut.hasRemaining()) {
                            bus.writeToSharedOutputLocked(pendingOut, fmt.sampleRate, frameBytes, 1)
                        }
                    }
                    if (!sharedOutputEosSent && !handoffBuffer.hasRemaining() && !pendingOut.hasRemaining()) {
                        bus.sendSharedEndOfStreamLocked()
                        sharedOutputEosSent = true
                    }
                }
            }
            else -> Unit
        }
    }

    override fun isEnded(): Boolean = when (role) {
        DeckRole.SOLO_DRIVER -> ended && sharedOutputEosSent && !hasPendingData()
        else -> ended && !hasPendingData()
    }

    override fun hasPendingData(): Boolean = when (role) {
        DeckRole.SOLO_DRIVER -> handoffBuffer.hasRemaining() || pendingOut.hasRemaining() || synchronized(bus.sinkLock) { bus.sharedHasPendingDataLocked() }
        DeckRole.INCOMING_FEEDER -> bus.incomingBufferedFrames() > 0
        DeckRole.OUTGOING_DRIVER -> pendingOut.hasRemaining()
        DeckRole.STANDBY, DeckRole.INACTIVE -> false
    }

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
        val fmt = configuredFormat ?: return AudioSink.CURRENT_POSITION_NOT_SET
        if (anchorPtsUs == C.TIME_UNSET) return AudioSink.CURRENT_POSITION_NOT_SET
        val rate = fmt.sampleRate.coerceAtLeast(8000)
        val frameBytes = (fmt.channelCount * YangCrossfadeMixer.sampleBytes(fmt.pcmEncoding)).coerceAtLeast(1)
        val submittedUs = submittedFrames * 1_000_000L / rate
        val currentRole = role
        val ringUs = if (currentRole == DeckRole.INCOMING_FEEDER) bus.incomingBufferedUs() else 0L
        val localPendingFrames = (handoffBuffer.remaining() + pendingOut.remaining()).toLong() / frameBytes
        val localPendingUs = localPendingFrames * 1_000_000L / rate
        val hwUs = if (currentRole != DeckRole.INACTIVE && currentRole != DeckRole.STANDBY) {
            bus.outputBufferedUs()
        } else {
            0L
        }
        val heardUs = (submittedUs - ringUs - localPendingUs - hwUs).coerceAtLeast(0L)
        val posUs = anchorPtsUs + heardUs
        lastReportedPosUs = if (lastReportedPosUs == C.TIME_UNSET) posUs else max(lastReportedPosUs, posUs)
        return lastReportedPosUs
    }

    override fun handleDiscontinuity() {
        listener?.onPositionDiscontinuity()
    }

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
        if (role == DeckRole.SOLO_DRIVER || role == DeckRole.OUTGOING_DRIVER) {
            bus.setSharedAudioAttributes(audioAttributes)
        }
    }

    override fun getAudioAttributes(): AudioAttributes = audioAttributes

    override fun setAudioSessionId(audioSessionId: Int) {
        if (role == DeckRole.SOLO_DRIVER || role == DeckRole.OUTGOING_DRIVER) {
            bus.setSharedAudioSessionId(audioSessionId)
        }
    }

    override fun setAuxEffectInfo(auxEffectInfo: AuxEffectInfo) {
        if (role == DeckRole.SOLO_DRIVER || role == DeckRole.OUTGOING_DRIVER) {
            bus.setSharedAuxEffectInfo(auxEffectInfo)
        }
    }

    override fun setPreferredDevice(audioDeviceInfo: AudioDeviceInfo?) {
        if (role == DeckRole.SOLO_DRIVER || role == DeckRole.OUTGOING_DRIVER) {
            bus.setSharedPreferredDevice(audioDeviceInfo)
        }
    }

    override fun enableTunnelingV21() {
        throw IllegalStateException("El DSP Yang no usa tunneling")
    }

    override fun disableTunneling() { }

    override fun setVolume(volume: Float) {
        if (role == DeckRole.SOLO_DRIVER) {
            bus.setMasterVolume(volume)
        }
    }

    override fun flush() {
        anchorPtsUs = C.TIME_UNSET
        submittedFrames = 0L
        lastReportedPosUs = C.TIME_UNSET
        ended = false
        sharedOutputEosSent = false
        handoffBuffer.clear()
        handoffBuffer.limit(0)
        pendingOut.clear()
        pendingOut.limit(0)
        when (role) {
            DeckRole.SOLO_DRIVER -> synchronized(bus.sinkLock) {
                bus.flushSharedOutputLocked()
            }
            DeckRole.INCOMING_FEEDER, DeckRole.STANDBY -> bus.clearIncomingRing()
            DeckRole.OUTGOING_DRIVER, DeckRole.INACTIVE -> Unit
        }
    }

    override fun reset() {
        flush()
        configuredFormat = null
        configured = false
        outputChannelMap = null
    }

    override fun release() {
        reset()
        // Shared output lifetime is owned by YangCrossfadeBus.release().
    }

    private fun ensurePendingCapacity(needed: Int) {
        if (pendingOut.capacity() < needed) {
            pendingOut = ByteBuffer.allocateDirect(max(needed, 64 * 1024)).order(ByteOrder.LITTLE_ENDIAN)
        }
    }

    private fun ensureStageCapacity(needed: Int) {
        if (stageOut.capacity() < needed) {
            stageOut = ByteBuffer.allocateDirect(max(needed, 64 * 1024)).order(ByteOrder.LITTLE_ENDIAN)
        }
    }
}
