// Adapted from Mochy-Music (GPL-3.0)
package com.yang.player.crossmix

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Per-deck stereo float DSP engine adapted from Mochy-Music's `CrossmixTransitionAudioProcessor`.
 * Keeps all 27 Crossmix styles (3-band isolator, vocal/side separator, SVF filters, 24 dB/oct
 * bass cut, 8s Hermite history deck for Loop/SpinBack/TapeStop, flanger, bitcrusher, rhythmic
 * gate, beat-synced ping-pong echo, Freeverb, noise riser/downlifter, width, pan & orbit).
 */
class CrossmixDeckDsp {
    private var rate = 0
    private var historyL = FloatArray(0)
    private var historyR = FloatArray(0)
    private var historyMask = 0
    private var writeHead = 0L

    private var echoL = FloatArray(0)
    private var echoR = FloatArray(0)
    private var echoCursor = 0
    private var echoToneL = 0f
    private var echoToneR = 0f
    private var echoLowL = 0f
    private var echoLowR = 0f

    private val reverb = Reverb()
    private val highPassL = Svf()
    private val highPassR = Svf()
    private val lowPassL = Svf()
    private val lowPassR = Svf()
    private val bandLowL = Svf()
    private val bandLowR = Svf()
    private val bandHighL = Svf()
    private val bandHighR = Svf()
    private val bassCutL1 = Svf()
    private val bassCutL2 = Svf()
    private val bassCutR1 = Svf()
    private val bassCutR2 = Svf()
    private var bassCutOn = false
    private var bassCutMix = 0f
    private val noiseFilter = Svf()

    private var flangerL = FloatArray(0)
    private var flangerR = FloatArray(0)
    private var flangerCursor = 0
    private var flangerPhase = 0.0

    private var crushHoldL = 0f
    private var crushHoldR = 0f
    private var crushCounter = 0f
    private var noiseSeed = 0x2545F491
    private var gateLevel = 1f

    private var deckMode = FxParams.Deck.Live
    private var readHead = 0.0
    private var deckSpeed = 1.0
    private var loopStart = 0.0
    private var loopFrames = 0.0
    private var loopMarkBeat = Float.NaN
    private var deckFade = 1f

    // Smoothed block parameters
    private var gain = 1f
    private var lowBand = 1f
    private var midBand = 1f
    private var highBand = 1f
    private var vocalCenterCut = 0f
    private var sideCut = 0f
    private var echoSend = 0f
    private var reverbSend = 0f
    private var flangerMix = 0f
    private var crush = 0f
    private var panAngle = 0f
    private var width = 1f
    private var noiseLevel = 0f
    private var started = false

    fun ready(sampleRate: Int): Boolean = rate == sampleRate && historyL.isNotEmpty()

    fun ensure(sampleRate: Int) {
        val safeRate = sampleRate.coerceAtLeast(8_000)
        if (rate == safeRate && historyL.isNotEmpty()) return
        rate = safeRate
        val historyFrames = Integer.highestOneBit(safeRate * HISTORY_SECONDS) * 2
        historyL = FloatArray(historyFrames)
        historyR = FloatArray(historyFrames)
        historyMask = historyFrames - 1
        val echoFrames = (safeRate * MAX_ECHO_SECONDS).toInt()
        echoL = FloatArray(echoFrames)
        echoR = FloatArray(echoFrames)
        val flangerFrames = (safeRate * 0.02f).toInt() + 4
        flangerL = FloatArray(flangerFrames)
        flangerR = FloatArray(flangerFrames)
        reverb.setup(safeRate)
        clearState()
    }

    fun release() {
        rate = 0
        historyL = FloatArray(0)
        historyR = FloatArray(0)
        echoL = FloatArray(0)
        echoR = FloatArray(0)
        flangerL = FloatArray(0)
        flangerR = FloatArray(0)
        reverb.release()
        clearState()
    }

    fun clearState() {
        historyL.fill(0f)
        historyR.fill(0f)
        writeHead = 0L
        echoL.fill(0f)
        echoR.fill(0f)
        echoCursor = 0
        echoToneL = 0f
        echoToneR = 0f
        echoLowL = 0f
        echoLowR = 0f
        reverb.clear()
        highPassL.clear(); highPassR.clear()
        lowPassL.clear(); lowPassR.clear()
        bandLowL.clear(); bandLowR.clear()
        bandHighL.clear(); bandHighR.clear()
        noiseFilter.clear()
        bassCutL1.clear(); bassCutL2.clear()
        bassCutR1.clear(); bassCutR2.clear()
        bassCutOn = false
        bassCutMix = 0f
        flangerL.fill(0f)
        flangerR.fill(0f)
        flangerCursor = 0
        flangerPhase = 0.0
        crushHoldL = 0f
        crushHoldR = 0f
        crushCounter = 0f
        deckMode = FxParams.Deck.Live
        loopMarkBeat = Float.NaN
        deckFade = 1f
        gateLevel = 1f
        gain = 1f
        lowBand = 1f
        midBand = 1f
        highBand = 1f
        vocalCenterCut = 0f
        sideCut = 0f
        echoSend = 0f
        reverbSend = 0f
        flangerMix = 0f
        crush = 0f
        panAngle = 0f
        width = 1f
        noiseLevel = 0f
        started = false
    }

    fun tailsQuiet(): Boolean = !reverb.ringing && abs(echoToneL) < 1e-6f && abs(echoToneR) < 1e-6f

    fun processBlock(
        inL: FloatArray,
        inR: FloatArray,
        outL: FloatArray,
        outR: FloatArray,
        frames: Int,
        params: FxParams,
        beat: Float,
        musicalBeatMs: Double,
        mediaPerBeatMs: Double,
    ) {
        if (frames <= 0 || rate <= 0 || historyL.isEmpty()) return
        if (!started) {
            gain = params.gain
            lowBand = params.lowBand
            midBand = params.midBand
            highBand = params.highBand
            vocalCenterCut = params.vocalCenterCut
            sideCut = params.sideCut
            echoSend = params.echoSend
            reverbSend = params.reverbSend
            flangerMix = params.flangerMix
            crush = params.crush
            width = params.width
            noiseLevel = params.noiseLevel
            started = true
        }

        val sr = rate.toFloat()
        val inv = 1f / frames
        val musicalBeatFrames = (musicalBeatMs.coerceAtLeast(150.0) * rate / 1_000.0)

        val gainT = params.gain
        val lowT = params.lowBand
        val midT = params.midBand
        val highT = params.highBand
        val vocalCutT = params.vocalCenterCut
        val sideCutT = params.sideCut
        val echoT = params.echoSend
        val reverbT = params.reverbSend
        val flangerT = params.flangerMix
        val crushT = params.crush
        val widthT = params.width
        val noiseT = params.noiseLevel
        val orbitAngle = if (params.orbit > 0f && !beat.isNaN()) {
            (params.orbit * sin(2.0 * PI * beat / params.orbitBeats.coerceAtLeast(1f))).toFloat()
        } else 0f
        val panT = (params.pan + orbitAngle).coerceIn(-1f, 1f)

        val hpOn = params.lowCutHz > 21f
        val lpOn = params.highCutHz < 19_000f
        if (hpOn) {
            highPassL.set(params.lowCutHz, params.resonance, sr)
            highPassR.copyCoefficients(highPassL)
        }
        if (lpOn) {
            lowPassL.set(params.highCutHz, params.resonance, sr)
            lowPassR.copyCoefficients(lowPassL)
        }
        val isolate = lowT != 1f || midT != 1f || highT != 1f ||
            lowBand != 1f || midBand != 1f || highBand != 1f ||
            vocalCutT > 0.001f || vocalCenterCut > 0.001f ||
            sideCutT > 0.001f || sideCut > 0.001f
        if (isolate) {
            bandLowL.set(220f, 0.6f, sr); bandLowR.copyCoefficients(bandLowL)
            bandHighL.set(2_600f, 0.6f, sr); bandHighR.copyCoefficients(bandHighL)
        }

        val bassCutWanted = params.bassCut > 0.001f
        if (bassCutWanted) bassCutOn = true
        val bassCutStep = 1f / (0.03f * sr)
        if (bassCutOn) {
            val hz = BASS_CUT_FROM_HZ * (BASS_CUT_TO_HZ / BASS_CUT_FROM_HZ).pow(params.bassCut.coerceIn(0f, 1f))
            bassCutL1.set(hz, BUTTERWORTH_Q1, sr); bassCutR1.copyCoefficients(bassCutL1)
            bassCutL2.set(hz, BUTTERWORTH_Q2, sr); bassCutR2.copyCoefficients(bassCutL2)
        }

        val noiseOn = noiseT > 0f || noiseLevel > 0.0001f
        if (noiseOn) noiseFilter.set(params.noiseHz, 1.6f, sr)

        val echoFrames = (params.echoBeats * musicalBeatFrames).coerceIn(32.0, (echoL.size - 2).toDouble()).toInt()
        val feedback = params.echoFeedback.coerceIn(0f, 0.92f)
        val echoInput = sqrt(1f - feedback * feedback)
        val toneCoefficient = 0.08f + 0.85f * params.echoTone
        reverb.configure(params.reverbSize, params.reverbFreeze)

        val gateOn = params.gateDepth > 0.001f && !beat.isNaN()
        val gateEdge = 1f / (0.002f * sr)
        val stepsPerFrame = params.gateDivision / musicalBeatFrames.toFloat()
        var gatePhase = if (gateOn) {
            frac((beat * mediaPerBeatMs / musicalBeatMs.coerceAtLeast(150.0)).toFloat() * params.gateDivision)
        } else 0f

        updateDeck(params, beat, musicalBeatMs, mediaPerBeatMs)

        val crushStep = 1f + crushT * 15f
        val crushLevels = 65_536f / (1 shl (crushT * 11f).toInt().coerceIn(0, 11))

        for (i in 0 until frames) {
            var l = inL[i]
            var r = inR[i]
            val dryL = l
            val dryR = r

            val w = (writeHead and historyMask.toLong()).toInt()
            historyL[w] = l
            historyR[w] = r
            writeHead++

            when (deckMode) {
                FxParams.Deck.Live -> Unit
                FxParams.Deck.Loop -> {
                    val offset = ((readHead - loopStart) % loopFrames).let { if (it < 0) it + loopFrames else it }
                    val pos = loopStart + offset
                    l = readHistory(historyL, pos)
                    r = readHistory(historyR, pos)
                    val seam = 0.003 * rate
                    if (offset > loopFrames - seam) {
                        val t = ((offset - (loopFrames - seam)) / seam).toFloat()
                        val head = loopStart + (offset - (loopFrames - seam))
                        l = l * (1f - t) + readHistory(historyL, head) * t
                        r = r * (1f - t) + readHistory(historyR, head) * t
                    }
                    readHead += 1.0
                }
                FxParams.Deck.SpinBack, FxParams.Deck.TapeStop -> {
                    l = readHistory(historyL, readHead)
                    r = readHistory(historyR, readHead)
                    readHead += deckSpeed
                    readHead = readHead.coerceIn((writeHead - historyL.size + 8).toDouble(), (writeHead - 1).toDouble())
                }
            }

            if (deckFade < 1f) {
                l = dryL + (l - dryL) * deckFade
                r = dryR + (r - dryR) * deckFade
                deckFade = min(1f, deckFade + 1f / (0.004f * sr))
            }

            gain += (gainT - gain) * inv * 4f
            lowBand += (lowT - lowBand) * inv * 4f
            midBand += (midT - midBand) * inv * 4f
            highBand += (highT - highBand) * inv * 4f
            vocalCenterCut += (vocalCutT - vocalCenterCut) * inv * 4f
            sideCut += (sideCutT - sideCut) * inv * 4f
            echoSend += (echoT - echoSend) * inv * 4f
            reverbSend += (reverbT - reverbSend) * inv * 4f
            flangerMix += (flangerT - flangerMix) * inv * 4f
            crush += (crushT - crush) * inv * 4f
            width += (widthT - width) * inv * 4f
            noiseLevel += (noiseT - noiseLevel) * inv * 4f
            panAngle += (panT - panAngle) * inv * 4f

            if (isolate) {
                val lowL = bandLowL.lowPass(l); val lowR = bandLowR.lowPass(r)
                val highL = bandHighL.highPass(l); val highR = bandHighR.highPass(r)
                var midL = l - lowL - highL
                var midR = r - lowR - highR
                if (vocalCenterCut > 0.001f || sideCut > 0.001f) {
                    val center = (midL + midR) * 0.5f * (1f - vocalCenterCut * 0.88f)
                    val side = (midL - midR) * 0.5f * (1f - sideCut * 0.82f)
                    midL = center + side
                    midR = center - side
                }
                l = lowL * lowBand + midL * midBand + highL * highBand
                r = lowR * lowBand + midR * midBand + highR * highBand
            }
            if (hpOn) { l = highPassL.highPass(l); r = highPassR.highPass(r) }
            if (lpOn) { l = lowPassL.lowPass(l); r = lowPassR.lowPass(r) }
            if (bassCutOn) {
                bassCutMix = if (bassCutWanted) min(1f, bassCutMix + bassCutStep) else max(0f, bassCutMix - bassCutStep)
                val cutL = bassCutL2.highPass(bassCutL1.highPass(l))
                val cutR = bassCutR2.highPass(bassCutR1.highPass(r))
                l += (cutL - l) * bassCutMix
                r += (cutR - r) * bassCutMix
            }

            if (flangerMix > 0.001f) {
                flangerPhase += params.flangerRateHz / sr
                if (flangerPhase >= 1.0) flangerPhase -= 1.0
                val delay = (0.0006 + 0.0042 * (0.5 + 0.5 * sin(2 * PI * flangerPhase))) * rate
                val readPos = flangerCursor - delay
                val fl = readRing(flangerL, readPos)
                val fr = readRing(flangerR, readPos + 0.0007 * rate)
                flangerL[flangerCursor] = l + fl * 0.55f
                flangerR[flangerCursor] = r + fr * 0.55f
                flangerCursor = (flangerCursor + 1) % flangerL.size
                l += (fl - l) * flangerMix * 0.5f
                r += (fr - r) * flangerMix * 0.5f
            }

            if (crush > 0.001f) {
                crushCounter += 1f
                if (crushCounter >= crushStep) {
                    crushCounter -= crushStep
                    crushHoldL = (l * crushLevels).roundToInt() / crushLevels
                    crushHoldR = (r * crushLevels).roundToInt() / crushLevels
                }
                l += (crushHoldL - l) * crush
                r += (crushHoldR - r) * crush
            }

            var gate = 1f
            if (gateOn) {
                gatePhase += stepsPerFrame
                if (gatePhase >= 1f) gatePhase -= floor(gatePhase)
                val open = gatePhase < params.gateDuty
                val target = if (open) 1f else 1f - params.gateDepth
                gateLevel += (target - gateLevel).coerceIn(-gateEdge, gateEdge)
                gate = gateLevel
            }

            val sendL = l
            val sendR = r
            var mixL = l * gain * gate
            var mixR = r * gain * gate

            if (echoSend > 0.0005f || (echoL.isNotEmpty() && abs(echoToneL) > 1e-6f)) {
                val read = (echoCursor - echoFrames + echoL.size) % echoL.size
                val el = echoL[read]
                val er = echoR[read]
                echoToneL += toneCoefficient * (el - echoToneL)
                echoToneR += toneCoefficient * (er - echoToneR)
                echoLowL += 0.004f * (echoToneL - echoLowL)
                echoLowR += 0.004f * (echoToneR - echoLowR)
                val wetL = echoToneL - echoLowL
                val wetR = echoToneR - echoLowR
                if (params.echoPingPong) {
                    echoL[echoCursor] = sendR * echoSend * echoInput + wetR * feedback + DENORMAL
                    echoR[echoCursor] = sendL * echoSend * echoInput + wetL * feedback + DENORMAL
                } else {
                    echoL[echoCursor] = sendL * echoSend * echoInput + wetL * feedback + DENORMAL
                    echoR[echoCursor] = sendR * echoSend * echoInput + wetR * feedback + DENORMAL
                }
                echoCursor = (echoCursor + 1) % echoL.size
                mixL += wetL
                mixR += wetR
            }

            if (reverbSend > 0.0005f || reverb.ringing) {
                reverb.process(sendL * reverbSend, sendR * reverbSend)
                mixL += reverb.outL
                mixR += reverb.outR
            }

            if (noiseLevel > 0.0001f) {
                noiseSeed = noiseSeed * 1_664_525 + 1_013_904_223
                val white = (noiseSeed ushr 9) * (1f / 4_194_304f) - 1f
                val band = noiseFilter.bandPass(white) * noiseLevel
                mixL += band
                mixR += band
            }

            if (width != 1f) {
                val mid = (mixL + mixR) * 0.5f
                val side = (mixL - mixR) * 0.5f * width
                mixL = mid + side
                mixR = mid - side
            }
            if (abs(panAngle) > 0.001f) {
                val angle = (panAngle + 1f) * (PI.toFloat() / 4f)
                mixL *= cos(angle) * SQRT2
                mixR *= sin(angle) * SQRT2
            }

            if (mixL.isNaN() || mixR.isNaN() || mixL.isInfinite() || mixR.isInfinite()) {
                mixL = 0f
                mixR = 0f
                clearState()
            }
            outL[i] = mixL
            outR[i] = mixR
        }

        if (bassCutOn && !bassCutWanted && bassCutMix <= 0f) {
            bassCutOn = false
            bassCutL1.clear(); bassCutL2.clear()
            bassCutR1.clear(); bassCutR2.clear()
        }
    }

    private fun updateDeck(p: FxParams, beat: Float, musicalBeatMs: Double, mediaPerBeatMs: Double) {
        val musicalBeatFrames = musicalBeatMs.coerceAtLeast(150.0) * rate / 1_000.0
        val live = (writeHead - 1).toDouble()
        when (p.deck) {
            FxParams.Deck.Live -> if (deckMode != FxParams.Deck.Live) {
                deckMode = FxParams.Deck.Live
                deckFade = 0f
                loopMarkBeat = Float.NaN
            }
            FxParams.Deck.Loop -> {
                val length = (p.deckAmount * musicalBeatFrames).coerceIn(64.0, historyL.size / 2.0)
                if (deckMode != FxParams.Deck.Loop || p.deckMark != loopMarkBeat) {
                    val beatsBack = (beat - p.deckMark).coerceAtLeast(0f) * mediaPerBeatMs / musicalBeatMs.coerceAtLeast(150.0)
                    loopStart = live - beatsBack * musicalBeatFrames
                    readHead = live
                    loopFrames = length
                    if (deckMode != FxParams.Deck.Loop) deckFade = 0f
                    deckMode = FxParams.Deck.Loop
                    loopMarkBeat = p.deckMark
                }
            }
            FxParams.Deck.SpinBack -> {
                if (deckMode != FxParams.Deck.SpinBack) {
                    readHead = live
                    deckMode = FxParams.Deck.SpinBack
                    deckFade = 0f
                }
                val t = p.deckAmount
                deckSpeed = -(3.2 * (1.0 - t) * (1.0 - t) + 0.02)
            }
            FxParams.Deck.TapeStop -> {
                if (deckMode != FxParams.Deck.TapeStop) {
                    readHead = live
                    deckMode = FxParams.Deck.TapeStop
                    deckFade = 0f
                }
                val t = p.deckAmount.toDouble()
                deckSpeed = max(0.0, 1.0 - t * sqrt(t))
            }
        }
    }

    private fun readHistory(buffer: FloatArray, position: Double): Float {
        val base = floor(position)
        val f = (position - base).toFloat()
        val i = base.toLong()
        val ym1 = buffer[((i - 1) and historyMask.toLong()).toInt()]
        val y0 = buffer[(i and historyMask.toLong()).toInt()]
        val y1 = buffer[((i + 1) and historyMask.toLong()).toInt()]
        val y2 = buffer[((i + 2) and historyMask.toLong()).toInt()]
        val c1 = 0.5f * (y1 - ym1)
        val c2 = ym1 - 2.5f * y0 + 2f * y1 - 0.5f * y2
        val c3 = 0.5f * (y2 - ym1) + 1.5f * (y0 - y1)
        return ((c3 * f + c2) * f + c1) * f + y0
    }

    private fun readRing(buffer: FloatArray, position: Double): Float {
        var p = position
        while (p < 0) p += buffer.size
        val i = p.toInt() % buffer.size
        val f = (p - floor(p)).toFloat()
        return buffer[i] + (buffer[(i + 1) % buffer.size] - buffer[i]) * f
    }

    private fun frac(x: Float): Float = x - floor(x)

    private class Svf {
        private var g = 0f; private var k = 1.414f; private var a1 = 0f; private var a2 = 0f; private var a3 = 0f
        private var ic1 = 0f; private var ic2 = 0f
        private var low = 0f; private var band = 0f; private var high = 0f

        fun set(cutoffHz: Float, q: Float, sampleRate: Float) {
            val fc = cutoffHz.coerceIn(10f, sampleRate * 0.45f)
            g = tan(PI.toFloat() * fc / sampleRate)
            k = 1f / q.coerceIn(0.3f, 8f)
            a1 = 1f / (1f + g * (g + k))
            a2 = g * a1
            a3 = g * a2
        }

        fun copyCoefficients(other: Svf) {
            g = other.g; k = other.k; a1 = other.a1; a2 = other.a2; a3 = other.a3
        }

        private fun tick(x: Float) {
            val v3 = x - ic2
            val v1 = a1 * ic1 + a2 * v3
            val v2 = ic2 + a2 * ic1 + a3 * v3
            ic1 = 2f * v1 - ic1 + DENORMAL
            ic2 = 2f * v2 - ic2 + DENORMAL
            low = v2; band = v1; high = x - k * v1 - v2
        }

        fun lowPass(x: Float): Float { tick(x); return low }
        fun highPass(x: Float): Float { tick(x); return high }
        fun bandPass(x: Float): Float { tick(x); return band * k }
        fun clear() { ic1 = 0f; ic2 = 0f; low = 0f; band = 0f; high = 0f }
    }

    private class Reverb {
        private val combTuning = intArrayOf(1116, 1188, 1277, 1356, 1422, 1491, 1557, 1617)
        private val allpassTuning = intArrayOf(556, 441, 341, 225)
        private val spread = 23
        private var combsL = arrayOf<FloatArray>()
        private var combsR = arrayOf<FloatArray>()
        private var combIndex = IntArray(8)
        private var combIndexR = IntArray(8)
        private val filterStoreL = FloatArray(8)
        private val filterStoreR = FloatArray(8)
        private var allL = arrayOf<FloatArray>()
        private var allR = arrayOf<FloatArray>()
        private var allIndex = IntArray(4)
        private var allIndexR = IntArray(4)
        private var feedback = 0.84f
        private var damp = 0.25f
        var outL = 0f; private set
        var outR = 0f; private set
        private var energy = 0f
        val ringing: Boolean get() = energy > 1e-6f

        fun setup(sampleRate: Int) {
            val scale = sampleRate / 44_100f
            combsL = Array(8) { FloatArray((combTuning[it] * scale).toInt()) }
            combsR = Array(8) { FloatArray(((combTuning[it] + spread) * scale).toInt()) }
            allL = Array(4) { FloatArray((allpassTuning[it] * scale).toInt()) }
            allR = Array(4) { FloatArray(((allpassTuning[it] + spread) * scale).toInt()) }
            clear()
        }

        fun release() {
            combsL = arrayOf(); combsR = arrayOf()
            allL = arrayOf(); allR = arrayOf()
            outL = 0f; outR = 0f; energy = 0f
        }

        fun clear() {
            combsL.forEach { it.fill(0f) }; combsR.forEach { it.fill(0f) }
            allL.forEach { it.fill(0f) }; allR.forEach { it.fill(0f) }
            filterStoreL.fill(0f); filterStoreR.fill(0f)
            combIndex.fill(0); combIndexR.fill(0)
            allIndex.fill(0); allIndexR.fill(0)
            outL = 0f; outR = 0f; energy = 0f
        }

        fun configure(size: Float, freeze: Float) {
            feedback = (0.7f + 0.28f * size.coerceIn(0f, 1f)) * (1f - freeze) + 0.995f * freeze
            damp = 0.3f * (1f - freeze)
        }

        fun process(inL: Float, inR: Float) {
            if (combsL.isEmpty()) return
            val input = (inL + inR) * 0.015f
            var l = 0f; var r = 0f
            for (c in 0 until 8) {
                l += comb(combsL[c], combIndex, c, filterStoreL, input)
                r += comb(combsR[c], combIndexR, c, filterStoreR, input)
            }
            for (a in 0 until 4) {
                l = allpass(allL[a], allIndex, a, l)
                r = allpass(allR[a], allIndexR, a, r)
            }
            outL = l * 2.6f
            outR = r * 2.6f
            energy = energy * 0.999f + (abs(outL) + abs(outR)) * 0.001f
        }

        private fun comb(buffer: FloatArray, index: IntArray, n: Int, store: FloatArray, input: Float): Float {
            val i = index[n]
            val output = buffer[i]
            store[n] = output * (1f - damp) + store[n] * damp + DENORMAL
            buffer[i] = input + store[n] * feedback
            index[n] = if (i + 1 >= buffer.size) 0 else i + 1
            return output
        }

        private fun allpass(buffer: FloatArray, index: IntArray, n: Int, input: Float): Float {
            val i = index[n]
            val buffered = buffer[i]
            val output = -input + buffered
            buffer[i] = input + buffered * 0.5f + DENORMAL
            index[n] = if (i + 1 >= buffer.size) 0 else i + 1
            return output
        }
    }

    companion object {
        const val BLOCK_FRAMES = 32
        private const val HISTORY_SECONDS = 8
        private const val MAX_ECHO_SECONDS = 2.5f
        private const val KNEE = 0.89f
        private const val BASS_CUT_FROM_HZ = 20f
        private const val BASS_CUT_TO_HZ = 200f
        private const val BUTTERWORTH_Q1 = 0.5412f
        private const val BUTTERWORTH_Q2 = 1.3066f
        private const val DENORMAL = 1e-20f
        private val SQRT2 = sqrt(2f)

        /** Transparent below -1 dBFS, smooth knee above: summed tails never hard-clip. */
        fun softLimit(x: Float): Float {
            if (x.isNaN() || x.isInfinite()) return 0f
            val a = abs(x)
            if (a <= KNEE) return x
            val over = (a - KNEE) / (1f - KNEE)
            val shaped = KNEE + (1f - KNEE) * (over / (1f + over))
            return (if (x < 0f) -shaped else shaped).coerceIn(-1f, 1f)
        }
    }
}
