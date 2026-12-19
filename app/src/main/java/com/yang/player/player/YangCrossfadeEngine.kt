package com.yang.player.player

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.ShuffleOrder
import com.yang.player.audio.BusDeckAudioSink
import com.yang.player.audio.CrossfadeConfig
import com.yang.player.audio.CrossfadeCurve
import com.yang.player.audio.CrossfadeStore
import com.yang.player.audio.CrossmixBusScript
import com.yang.player.audio.DeckRole
import com.yang.player.audio.YangCrossfadeBus
import com.yang.player.audio.YinConnector
import com.yang.player.crossmix.CrossmixAnalysisRepository
import com.yang.player.crossmix.CrossmixPlan
import com.yang.player.crossmix.CrossmixPlanner
import com.yang.player.crossmix.CrossmixStyle
import com.yang.player.crossmix.CrossmixTrackInput
import com.yang.player.online.OnlinePlayback
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * Dual-player Crossmix coordinator combining Mochy-Music's GPLv3 planner, background BPM/key
 * analysis, and 27-style DJ DSP with Yang's single-output `YangCrossfadeBus` so Yin Control,
 * Direct HAL, Hi-Res PCM, and YouTube streaming keep playing without audio cuts.
 */
@UnstableApi
class YangCrossfadeEngine(
    context: Context,
    private val swappable: SwappableExoPlayer,
    private val bus: YangCrossfadeBus,
    initialDeckSink: BusDeckAudioSink,
    private val isDsdItem: (MediaItem?) -> Boolean,
    private val onPlayerPromoted: (newActive: ExoPlayer, oldOutgoing: ExoPlayer) -> Unit
) {
    private val tag = "YangCrossfade"
    private val appContext = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private val store = CrossfadeStore.get(appContext)
    private val yinConnector = YinConnector.get(appContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val analyses = CrossmixAnalysisRepository(appContext) { OnlinePlayback.factory(appContext) }

    private var activeDeckSink: BusDeckAudioSink = initialDeckSink
    private var standbyPlayer: ExoPlayer? = null
    private var standbySink: BusDeckAudioSink? = null
    private var standbyPairKey: String? = null
    private var standbyTargetIndex: Int = C.INDEX_UNSET
    private var standbyStartMs: Long = 0L

    private var fadingOutgoing: ExoPlayer? = null
    private var fadingOutgoingSink: BusDeckAudioSink? = null
    private var pendingPromotionIncoming: ExoPlayer? = null
    private var pendingPromotionOutgoing: ExoPlayer? = null
    private var pendingTransitionReason: Int = Player.MEDIA_ITEM_TRANSITION_REASON_AUTO

    private var plannedPairKey: String? = null
    private var plannedMix: CrossmixPlan? = null
    private var plannedContinuousAlbum: Boolean = false
    private var analysisJob: Job? = null
    private var activeScript: CrossmixBusScript? = null

    private var prefetchedForId: String? = null
    private var failedPairKey: String? = null

    private var released = false
    private var internalSwap = false

    private var fadeActive = false
    private var fadeLaunchUptimeMs = 0L
    private var fadeDurationMs = 0L

    private var lastConfigKey: String = ""

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (released) return
            val nextDelay = stepMonitor()
            if (nextDelay > 0L) {
                handler.postDelayed(this, nextDelay)
            }
        }
    }

    private val fadeTickRunnable = object : Runnable {
        override fun run() {
            if (released || !fadeActive) return
            if (stepFade()) {
                handler.postDelayed(this, FADE_FRAME_MS)
            }
        }
    }

    private val activeListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (released || internalSwap) return
            if (isPlaying) {
                scheduleMonitor(MONITOR_SLOW_MS)
            } else if (!swappable.current.playWhenReady) {
                if (fadeActive) {
                    finishFade()
                    bus.pauseSharedOutput()
                }
                discardStandby()
                stopMonitor()
            }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (released || internalSwap) return
            if (!playWhenReady) {
                if (fadeActive) {
                    finishFade()
                    bus.pauseSharedOutput()
                }
                discardStandby()
                stopMonitor()
            } else if (swappable.current.isPlaying) {
                scheduleMonitor(MONITOR_SLOW_MS)
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (released || internalSwap) return
            if (playbackState == Player.STATE_IDLE || playbackState == Player.STATE_ENDED) {
                if (fadeActive) finishFade()
                discardStandby()
                stopMonitor()
            } else if (swappable.current.isPlaying) {
                scheduleMonitor(MONITOR_SLOW_MS)
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (released || internalSwap) return
            failedPairKey = null
            prefetchedForId = null
            clearPlan()
            if (fadeActive && reason != Player.MEDIA_ITEM_TRANSITION_REASON_SEEK) {
                finishFade()
            }
            validateStandby()
            scheduleMonitor(MONITOR_SLOW_MS)
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int
        ) {
            if (released || internalSwap) return
            if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                if (fadeActive) finishFade()
                discardStandby()
                scheduleMonitor(MONITOR_SLOW_MS)
            }
        }

        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            if (released || internalSwap) return
            validateStandby()
        }

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            if (released || internalSwap) return
            clearPlan()
            validateStandby()
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            if (released || internalSwap) return
            validateStandby()
        }
    }

    init {
        bus.onOutgoingEnded = {
            handler.post { handleOutgoingEndedEarly() }
        }
        swappable.addListener(activeListener)
        lastConfigKey = configPlanKey(store.current())

        scope.launch {
            store.config.collectLatest { config ->
                if (released) return@collectLatest
                val nextKey = configPlanKey(config)
                if (nextKey != lastConfigKey) {
                    lastConfigKey = nextKey
                    clearPlan()
                    failedPairKey = null
                    if (!config.enabled) {
                        store.setStatus("")
                        discardStandby()
                    } else if (swappable.current.isPlaying) {
                        scheduleMonitor(MONITOR_FAST_MS)
                    }
                }
            }
        }
        scope.launch {
            store.testMixRequests.collectLatest {
                if (!released) triggerTestMix()
            }
        }

        if (swappable.current.isPlaying) scheduleMonitor(MONITOR_SLOW_MS)
    }

    /** Jumps a few seconds before the planned crossmix point so the user can audition the style live. */
    fun triggerTestMix() {
        if (released) return
        val config = store.current()
        if (!config.enabled) {
            store.setStatus("Activa Crossmix para probar la mezcla.")
            return
        }
        val current = swappable.current
        val currentItem = current.currentMediaItem ?: run {
            store.setStatus("Reproduce una canción primero.")
            return
        }
        val nextIdx = current.nextMediaItemIndex
        if (nextIdx == C.INDEX_UNSET || nextIdx !in 0 until current.mediaItemCount) {
            store.setStatus("No hay una siguiente canción en la cola.")
            return
        }
        val nextItem = current.getMediaItemAt(nextIdx)
        if (!canCrossfade(config, currentItem, nextItem)) {
            store.setStatus("No disponible para esta pista (DSD / DoP / temporizador).")
            return
        }
        val durationMs = current.duration
        if (durationMs == C.TIME_UNSET || durationMs <= 10_000L) {
            store.setStatus("Canción demasiado corta para mezclar.")
            return
        }
        if (fadeActive) finishFade()
        plannedContinuousAlbum = false
        failedPairKey = null
        discardStandby()

        val effectiveMs = CrossfadeStore.effectiveDurationMs(config.durationMs, durationMs)
        val outStartMs = plannedMix?.outStartMs ?: (durationMs - effectiveMs).coerceAtLeast(0L)
        val jumpTarget = (outStartMs - 4_000L).coerceIn(0L, (durationMs - 1_500L).coerceAtLeast(0L))
        current.seekTo(jumpTarget)
        current.playWhenReady = true
        store.setStatus("Probando mezcla…")
        scheduleMonitor(MONITOR_FAST_MS)
    }

    /** Attempts a smooth manual-skip crossmix when jumping between tracks. Returns true if handled. */
    fun tryManualCrossfade(targetIndex: Int, positionMs: Long): Boolean {
        if (released) return false
        val config = store.current()
        if (!config.enabled || !config.manualSkipFade) return false
        val current = swappable.current
        if (!current.isPlaying) return false
        if (targetIndex !in 0 until current.mediaItemCount) return false
        val currentIdx = current.currentMediaItemIndex
        if (targetIndex == currentIdx) return false

        val currentItem = current.currentMediaItem ?: return false
        val targetItem = current.getMediaItemAt(targetIndex)
        if (!canCrossfade(config, currentItem, targetItem)) return false
        if (current.currentPosition.coerceAtLeast(0L) < 500L) return false

        if (fadeActive) {
            finishFade()
        }

        val activeNow = swappable.current
        val safePos = positionMs.coerceAtLeast(0L)

        val reusableStandby = standbyPlayer?.takeIf {
            standbyTargetIndex == targetIndex && standbyStartMs == safePos && it.playerError == null
        }
        val incoming: ExoPlayer
        val incomingSink: BusDeckAudioSink
        if (reusableStandby != null && standbySink != null) {
            incoming = reusableStandby
            incomingSink = standbySink!!
            standbyPlayer = null
            standbySink = null
            standbyPairKey = null
            standbyTargetIndex = C.INDEX_UNSET
            standbyStartMs = 0L
        } else {
            discardStandby()
            val built = buildDeckPlayer(activeNow, targetIndex, safePos) ?: return false
            incoming = built.first
            incomingSink = built.second
            incoming.prepare()
        }

        val skipStyle = config.selectedStyle?.takeIf {
            !it.entersAtEnd || it == CrossmixStyle.EchoOut || it == CrossmixStyle.TapeStop || it == CrossmixStyle.Backspin
        } ?: CrossmixStyle.SilkBlend
        val script = CrossmixBusScript(
            style = skipStyle,
            variation = 0,
            lengthBeats = 8f,
            swapBeat = skipStyle.swapAt(8).toFloat(),
            tailBeats = skipStyle.tailBeats.coerceAtMost(8),
            beatMs = MANUAL_SKIP_FADE_MS / 8.0,
            inMusicalBeatMs = MANUAL_SKIP_FADE_MS / 8.0,
            yieldAmount = 0f,
            inSpeed = 1f
        )

        return launchCrossmix(
            outgoing = activeNow,
            incoming = incoming,
            incomingSink = incomingSink,
            script = script,
            transitionReason = Player.MEDIA_ITEM_TRANSITION_REASON_SEEK
        )
    }

    /** Called by `YangDopForwardingPlayer` on external resets (new queue, stop, DoP handoff, plain seek). */
    fun onExternalReset(reason: String) {
        if (released) return
        Log.d(tag, "External reset ($reason)")
        failedPairKey = null
        prefetchedForId = null
        clearPlan()
        discardStandby()
        if (fadeActive) {
            finishFade()
        } else {
            store.setMixingLabel("")
        }
    }

    fun release() {
        if (released) return
        released = true
        stopMonitor()
        handler.removeCallbacks(fadeTickRunnable)
        store.setMixingLabel("")
        clearPlan()
        scope.cancel()
        analyses.release()
        bus.onOutgoingEnded = null
        swappable.removeListener(activeListener)
        discardStandby()
        pendingPromotionIncoming = null
        pendingPromotionOutgoing = null
        if (fadeActive) {
            fadeActive = false
            activeScript = null
            bus.promoteIncomingToSolo(activeDeckSink, fadingOutgoingSink, forceFullGain = true)
        }
        releaseOutgoingQuietly()
    }

    private fun configPlanKey(config: CrossfadeConfig): String =
        "${config.enabled}|${config.smartMix}|${config.styleName}|${config.length}|${config.tempoMatch}|${config.stunts}|${config.respectContinuousAlbums}|${config.durationSec}"

    private fun clearPlan() {
        analysisJob?.cancel()
        analysisJob = null
        plannedPairKey = null
        plannedMix = null
        plannedContinuousAlbum = false
    }

    private fun ensurePlanFor(
        currentItem: MediaItem,
        nextItem: MediaItem,
        pairKey: String,
        durationMs: Long,
        config: CrossfadeConfig
    ) {
        if (plannedPairKey == pairKey) return
        analysisJob?.cancel()
        plannedPairKey = pairKey
        plannedMix = null
        plannedContinuousAlbum = false

        if (!config.smartMix) {
            val style = config.selectedStyle ?: CrossmixStyle.SilkBlend
            store.setStatus("Listo · ${style.label} (${config.durationSec} s)")
            return
        }

        analysisJob = scope.launch {
            store.setStatus("Analizando BPM y compases…")
            try {
                val (outAnalysis, inAnalysis) = coroutineScope {
                    val outJob = async(Dispatchers.IO) { analyses.analyze(currentItem, wholeTrack = true) }
                    val inJob = async(Dispatchers.IO) { analyses.analyze(nextItem, wholeTrack = false) }
                    outJob.await() to inJob.await()
                }
                if (released || plannedPairKey != pairKey) return@launch

                if (config.respectContinuousAlbums) {
                    val outAlbum = cleanAlbum(currentItem)
                    val inAlbum = cleanAlbum(nextItem)
                    val seamlessOut = outAnalysis != null && outAnalysis.complete && outAnalysis.trailingSilenceStartMs >= durationMs - 250L
                    val seamlessIn = inAnalysis != null && inAnalysis.leadingSilenceEndMs <= 250L
                    if (outAlbum != null && outAlbum == inAlbum && seamlessOut && seamlessIn) {
                        plannedContinuousAlbum = true
                        store.setStatus("Álbum continuo · sin cortes")
                        return@launch
                    }
                }

                val plan = withContext(Dispatchers.Default) {
                    CrossmixPlanner.plan(
                        outgoing = CrossmixTrackInput(currentItem.mediaId, durationMs, outAnalysis, null),
                        incoming = CrossmixTrackInput(nextItem.mediaId, 0L, inAnalysis, null),
                        settings = config.toCrossmixSettings()
                    )
                }
                if (released || plannedPairKey != pairKey) return@launch
                plannedMix = plan
                val bpmTag = outAnalysis?.bpm?.takeIf { it.isFinite() }?.let { " · ${it.roundToInt()} BPM" }.orEmpty()
                val matchTag = if (plan.beatMatched) " · BPM sincronizado" else ""
                store.setStatus("${plan.displayLabel} en ${formatClock(plan.outStartMs)}$matchTag$bpmTag")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                Log.w(tag, "Crossmix planning failed: ${error.message}")
                if (!released && plannedPairKey == pairKey) {
                    val style = config.selectedStyle ?: CrossmixStyle.SilkBlend
                    store.setStatus("Listo · ${style.label} (${config.durationSec} s)")
                }
            }
        }
    }

    private fun cleanAlbum(item: MediaItem): String? {
        val raw = item.mediaMetadata.albumTitle?.toString()?.trim().orEmpty()
        if (raw.isEmpty() || raw.equals("YouTube", true) || raw.equals("Unknown", true) || raw.equals("Desconocido", true)) {
            return null
        }
        return raw.lowercase()
    }

    private fun canCrossfade(
        config: CrossfadeConfig,
        currentItem: MediaItem?,
        nextItem: MediaItem?
    ): Boolean {
        if (!config.enabled) return false
        if (currentItem == null || nextItem == null) return false
        if (isDsdItem(currentItem) || isDsdItem(nextItem)) return false
        if (yinConnector.state.value.dopActive) return false
        if (SleepTimerStore.state.value.mode == SleepMode.END_OF_TRACK) return false
        return true
    }

    private fun stepMonitor(): Long {
        if (released || fadeActive) return 0L
        val current = swappable.current
        if (!current.isPlaying) return 0L
        val config = store.current()
        if (!config.enabled) {
            discardStandby()
            return MONITOR_SLOW_MS
        }
        if (current.repeatMode == Player.REPEAT_MODE_ONE) {
            discardStandby()
            return MONITOR_SLOW_MS
        }

        val nextIdx = current.nextMediaItemIndex
        if (nextIdx == C.INDEX_UNSET || nextIdx !in 0 until current.mediaItemCount) {
            discardStandby()
            return MONITOR_SLOW_MS
        }

        val currentItem = current.currentMediaItem ?: return MONITOR_SLOW_MS
        val nextItem = current.getMediaItemAt(nextIdx)
        if (!canCrossfade(config, currentItem, nextItem)) {
            discardStandby()
            return MONITOR_SLOW_MS
        }

        val durationMs = current.duration
        if (durationMs == C.TIME_UNSET || durationMs <= 0L) return MONITOR_SLOW_MS

        val effectiveMs = CrossfadeStore.effectiveDurationMs(config.durationMs, durationMs)
        if (effectiveMs <= 0L) return MONITOR_SLOW_MS

        val posMs = current.currentPosition.coerceAtLeast(0L)
        val remainingMs = (durationMs - posMs).coerceAtLeast(0L)
        val trackKey = currentItem.mediaId.ifEmpty { posMs.toString() }
        val pairKey = pairKey(currentItem.mediaId, nextItem.mediaId, nextIdx)

        ensurePlanFor(currentItem, nextItem, pairKey, durationMs, config)
        if (plannedContinuousAlbum) {
            discardStandby()
            return MONITOR_SLOW_MS
        }

        val plan = plannedMix?.takeIf { plannedPairKey == pairKey }
        val triggerPos = (plan?.outStartMs ?: (durationMs - effectiveMs)).coerceAtLeast(0L)
        val leadRemainingMs = (triggerPos - posMs).coerceAtLeast(0L)
        val inStartMs = plan?.inStartMs ?: 0L

        // Stage 1: pre-resolve & pre-buffer upcoming YouTube stream ~16s before fade point.
        if (leadRemainingMs <= PREFETCH_LEAD_MS && prefetchedForId != trackKey) {
            prefetchedForId = trackKey
            val nextUri = itemUri(nextItem)
            if (nextUri != null && nextUri.startsWith("yangyoutube://")) {
                OnlinePlayback.prefetch(appContext, nextUri, YOUTUBE_PREFETCH_BYTES)
            }
        }

        // Discard standby if user scrubbed far behind the trigger window.
        if (standbyPlayer != null && (posMs + 12_000L < triggerPos || standbyStartMs != inStartMs)) {
            discardStandby()
        }

        // Stage 2: prepare standby ExoPlayer ~8s before the fade trigger.
        if (leadRemainingMs <= PREARM_LEAD_MS && standbyPairKey != pairKey && failedPairKey != pairKey) {
            prepareStandby(current, nextIdx, pairKey, inStartMs)
        }

        // Stage 3: trigger crossmix once we reach triggerPos.
        if (posMs >= triggerPos && posMs >= MIN_POS_FOR_AUTO_FADE_MS) {
            if (failedPairKey == pairKey) return MONITOR_SLOW_MS
            val standby = standbyPlayer
            val sSink = standbySink
            if (standby == null || sSink == null || standbyPairKey != pairKey) {
                if (remainingMs > 2_500L) {
                    prepareStandby(current, nextIdx, pairKey, inStartMs)
                    return MONITOR_FAST_MS
                }
                return MONITOR_SLOW_MS
            }
            if (standby.playerError != null) {
                Log.w(tag, "Standby failed: ${standby.playerError?.errorCodeName}")
                discardStandby()
                failedPairKey = pairKey
                return MONITOR_SLOW_MS
            }
            if (standby.playbackState != Player.STATE_READY) {
                if (remainingMs > 1_200L) return MONITOR_FAST_MS
                Log.w(tag, "Standby not ready in time, letting current track play through")
                discardStandby()
                failedPairKey = pairKey
                return MONITOR_SLOW_MS
            }

            standbyPlayer = null
            standbySink = null
            standbyPairKey = null
            standbyTargetIndex = C.INDEX_UNSET
            standbyStartMs = 0L

            val script = if (plan != null) {
                CrossmixBusScript(
                    style = plan.style,
                    variation = plan.variation,
                    lengthBeats = plan.lengthBeats.toFloat(),
                    swapBeat = plan.swapBeat.toFloat(),
                    tailBeats = plan.style.tailBeats,
                    beatMs = plan.outBeatMs,
                    inMusicalBeatMs = plan.inMediaPerBeat,
                    yieldAmount = plan.yieldAmount,
                    inSpeed = plan.inSpeed
                )
            } else {
                val fallbackStyle = config.selectedStyle
                    ?: if (config.curve == CrossfadeCurve.SILK_BLEND) CrossmixStyle.SilkBlend else CrossmixStyle.FilterSweep
                val fallbackBeatMs = effectiveMs / 16.0
                CrossmixBusScript(
                    style = fallbackStyle,
                    variation = 0,
                    lengthBeats = 16f,
                    swapBeat = fallbackStyle.swapAt(16).toFloat(),
                    tailBeats = fallbackStyle.tailBeats,
                    beatMs = fallbackBeatMs,
                    inMusicalBeatMs = fallbackBeatMs,
                    yieldAmount = 0f,
                    inSpeed = 1f
                )
            }

            val launched = launchCrossmix(
                outgoing = current,
                incoming = standby,
                incomingSink = sSink,
                script = script,
                transitionReason = Player.MEDIA_ITEM_TRANSITION_REASON_AUTO
            )
            if (launched) return 0L
        }

        val msUntilTrigger = triggerPos - posMs
        return if (msUntilTrigger <= 1_500L) MONITOR_FAST_MS else MONITOR_SLOW_MS
    }

    private fun prepareStandby(current: ExoPlayer, nextIndex: Int, pairKey: String, startPositionMs: Long) {
        discardStandby()
        val built = buildDeckPlayer(current, nextIndex, startPositionMs) ?: run {
            failedPairKey = pairKey
            return
        }
        val (player, sink) = built
        standbyPlayer = player
        standbySink = sink
        standbyPairKey = pairKey
        standbyTargetIndex = nextIndex
        standbyStartMs = startPositionMs
        runCatching {
            player.prepare()
        }.onFailure { err ->
            Log.w(tag, "Standby prepare failed: ${err.message}")
            discardStandby()
            failedPairKey = pairKey
        }
    }

    private fun buildDeckPlayer(
        template: ExoPlayer,
        targetIndex: Int,
        startPositionMs: Long
    ): Pair<ExoPlayer, BusDeckAudioSink>? {
        val deckSink = bus.createDeckSink(DeckRole.STANDBY)
        return try {
            val renderers = YangRenderersFactory(appContext, deckSink)
            val audioAttrs = AudioAttributes.Builder()
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                .setUsage(C.USAGE_MEDIA)
                .build()
            val player = ExoPlayer.Builder(appContext, renderers)
                .setLoadControl(
                    DefaultLoadControl.Builder()
                        .setBufferDurationsMs(4_000, 20_000, 500, 1_000)
                        .build()
                )
                .setMediaSourceFactory(
                    DefaultMediaSourceFactory(appContext).setDataSourceFactory(OnlinePlayback.factory(appContext))
                )
                .setAudioAttributes(audioAttrs, /* handleAudioFocus = */ false)
                .setHandleAudioBecomingNoisy(false)
                .setWakeMode(C.WAKE_MODE_LOCAL)
                .build()
            player.trackSelectionParameters = TrackSelectionParameters.Builder(appContext)
                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
                .build()
            val items = (0 until template.mediaItemCount).map { template.getMediaItemAt(it) }
            player.setMediaItems(items, targetIndex, startPositionMs)
            player.repeatMode = template.repeatMode
            player.shuffleModeEnabled = template.shuffleModeEnabled
            if (template.shuffleModeEnabled) {
                copyPlayOrder(template, player)
            }
            player.playWhenReady = false
            player to deckSink
        } catch (error: Throwable) {
            Log.w(tag, "Failed to create standby deck: ${error.message}")
            deckSink.role = DeckRole.INACTIVE
            null
        }
    }

    private fun copyPlayOrder(from: Player, to: ExoPlayer) {
        val timeline = from.currentTimeline
        if (timeline.isEmpty || timeline.windowCount != to.mediaItemCount) return
        val order = ArrayList<Int>(timeline.windowCount)
        var index = timeline.getFirstWindowIndex(true)
        while (index != C.INDEX_UNSET && order.size < timeline.windowCount) {
            order += index
            index = timeline.getNextWindowIndex(index, Player.REPEAT_MODE_OFF, true)
        }
        if (order.size != timeline.windowCount) return
        to.setShuffleOrder(ShuffleOrder.DefaultShuffleOrder(order.toIntArray(), System.currentTimeMillis()))
    }

    private fun launchCrossmix(
        outgoing: ExoPlayer,
        incoming: ExoPlayer,
        incomingSink: BusDeckAudioSink,
        script: CrossmixBusScript,
        transitionReason: Int
    ): Boolean {
        val outgoingSink = activeDeckSink
        return try {
            outgoing.pauseAtEndOfMediaItems = true
            bus.beginCrossmix(outgoingSink, incomingSink, script)

            fadingOutgoing = outgoing
            fadingOutgoingSink = outgoingSink
            activeDeckSink = incomingSink
            activeScript = script
            prefetchedForId = null
            failedPairKey = null

            fadeActive = true
            fadeLaunchUptimeMs = SystemClock.uptimeMillis()
            fadeDurationMs = ((script.lengthBeats + script.tailBeats) * script.beatMs).toLong().coerceAtLeast(1_500L)
            store.setStatus("Mezclando: ${script.style.label}")
            store.setMixingLabel("Mezclando · ${script.style.label}")

            if (script.style.entersAtEnd) {
                // Hold incoming in STANDBY until the drop cue approaches, then wake and promote seamlessly.
                incoming.playWhenReady = false
                pendingPromotionIncoming = incoming
                pendingPromotionOutgoing = outgoing
                pendingTransitionReason = transitionReason
            } else {
                pendingPromotionIncoming = null
                pendingPromotionOutgoing = null
                incoming.playWhenReady = true
                internalSwap = true
                try {
                    swappable.swap(incoming, transitionReason)
                    onPlayerPromoted(incoming, outgoing)
                } finally {
                    internalSwap = false
                }
            }

            handler.removeCallbacks(fadeTickRunnable)
            handler.post(fadeTickRunnable)
            true
        } catch (error: Throwable) {
            Log.w(tag, "Unable to launch crossmix: ${error.message}")
            bus.abortToOutgoingSolo(outgoingSink, incomingSink)
            runCatching {
                incoming.stop()
                incoming.clearMediaItems()
                incoming.release()
            }
            activeDeckSink = outgoingSink
            fadingOutgoing = null
            fadingOutgoingSink = null
            pendingPromotionIncoming = null
            pendingPromotionOutgoing = null
            activeScript = null
            fadeActive = false
            store.setMixingLabel("")
            false
        }
    }

    private fun promotePendingDrop() {
        val incoming = pendingPromotionIncoming ?: return
        val outgoing = pendingPromotionOutgoing ?: return
        pendingPromotionIncoming = null
        pendingPromotionOutgoing = null
        bus.wakeIncomingForDrop(activeDeckSink)
        incoming.playWhenReady = true
        internalSwap = true
        try {
            swappable.swap(incoming, pendingTransitionReason)
            onPlayerPromoted(incoming, outgoing)
        } finally {
            internalSwap = false
        }
    }

    private fun stepFade(): Boolean {
        if (!fadeActive) return false
        val script = activeScript ?: run {
            finishFade()
            return false
        }
        val now = SystemClock.uptimeMillis()
        val waitedMs = (now - fadeLaunchUptimeMs).coerceAtLeast(0L)

        if (script.style.entersAtEnd) {
            if (bus.incomingPreWakeNeeded) {
                pendingPromotionIncoming?.let {
                    bus.wakeIncomingForDrop(activeDeckSink)
                    if (!it.playWhenReady) it.playWhenReady = true
                }
            }
            if (bus.incomingDropReached && pendingPromotionIncoming != null) {
                promotePendingDrop()
            }
        } else if (!bus.incomingHasAudio) {
            if (swappable.current.playerError != null ||
                waitedMs >= MAX_INCOMING_WAIT_MS ||
                bus.outgoingEndedDuringFade
            ) {
                finishFade()
                return false
            }
            return true
        }

        if (bus.crossmixComplete || bus.outgoingEndedDuringFade) {
            if (pendingPromotionIncoming != null) promotePendingDrop()
            finishFade()
            return false
        }

        val hardTimeoutMs = fadeDurationMs + (4f * script.beatMs).toLong() + 4_000L
        if (waitedMs >= hardTimeoutMs) {
            if (pendingPromotionIncoming != null) promotePendingDrop()
            finishFade()
            return false
        }
        return true
    }

    private fun handleOutgoingEndedEarly() {
        if (released || !fadeActive) return
        Log.d(tag, "Outgoing reached EOS during crossmix; promoting incoming smoothly")
        if (pendingPromotionIncoming != null) promotePendingDrop()
        finishFade()
    }

    private fun finishFade() {
        handler.removeCallbacks(fadeTickRunnable)
        if (pendingPromotionIncoming != null) promotePendingDrop()
        fadeActive = false
        activeScript = null
        store.setMixingLabel("")
        val outgoingSink = fadingOutgoingSink
        bus.promoteIncomingToSolo(activeDeckSink, outgoingSink, forceFullGain = true)
        releaseOutgoingQuietly()
        if (!released && swappable.current.isPlaying) {
            scheduleMonitor(MONITOR_SLOW_MS)
        }
    }

    private fun releaseOutgoingQuietly() {
        val out = fadingOutgoing
        fadingOutgoing = null
        fadingOutgoingSink = null
        out?.let {
            runCatching {
                it.stop()
                it.clearMediaItems()
                it.release()
            }
        }
    }

    private fun validateStandby() {
        val standby = standbyPlayer ?: return
        val current = swappable.current
        val nextIdx = current.nextMediaItemIndex
        if (nextIdx == C.INDEX_UNSET || nextIdx !in 0 until current.mediaItemCount) {
            discardStandby()
            return
        }
        val expectedKey = pairKey(
            current.currentMediaItem?.mediaId.orEmpty(),
            current.getMediaItemAt(nextIdx).mediaId,
            nextIdx
        )
        if (standbyPairKey != expectedKey ||
            standby.mediaItemCount != current.mediaItemCount ||
            standby.shuffleModeEnabled != current.shuffleModeEnabled ||
            standby.repeatMode != current.repeatMode
        ) {
            discardStandby()
        }
    }

    private fun discardStandby() {
        val old = standbyPlayer
        val oldSink = standbySink
        standbyPlayer = null
        standbySink = null
        standbyPairKey = null
        standbyTargetIndex = C.INDEX_UNSET
        standbyStartMs = 0L
        oldSink?.role = DeckRole.INACTIVE
        old?.let {
            runCatching {
                it.stop()
                it.clearMediaItems()
                it.release()
            }
        }
    }

    private fun pairKey(outId: String, inId: String, nextIdx: Int): String = "$outId->$inId@$nextIdx"

    private fun formatClock(ms: Long): String {
        val total = (ms / 1_000L).coerceAtLeast(0L)
        return "%d:%02d".format(total / 60L, total % 60L)
    }

    private fun itemUri(item: MediaItem): String? =
        item.localConfiguration?.uri?.toString()
            ?: item.requestMetadata.mediaUri?.toString()
            ?: item.mediaMetadata.extras?.getString("yangUri")

    private fun scheduleMonitor(delayMs: Long) {
        handler.removeCallbacks(pollRunnable)
        if (!released && !fadeActive && swappable.current.isPlaying) {
            handler.postDelayed(pollRunnable, delayMs)
        }
    }

    private fun stopMonitor() {
        handler.removeCallbacks(pollRunnable)
    }

    companion object {
        private const val MONITOR_SLOW_MS = 250L
        private const val MONITOR_FAST_MS = 40L
        private const val FADE_FRAME_MS = 16L
        private const val PREFETCH_LEAD_MS = 16_000L
        private const val PREARM_LEAD_MS = 8_000L
        private const val MAX_INCOMING_WAIT_MS = 4_000L
        private const val MANUAL_SKIP_FADE_MS = 2_000L
        private const val YOUTUBE_PREFETCH_BYTES = 512L * 1024L
        private const val MIN_POS_FOR_AUTO_FADE_MS = 3_000L
    }
}
