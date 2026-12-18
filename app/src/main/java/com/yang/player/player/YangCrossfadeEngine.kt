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
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.yang.player.audio.CaptureAudioSink
import com.yang.player.audio.CrossfadeConfig
import com.yang.player.audio.CrossfadeCurve
import com.yang.player.audio.CrossfadeStore
import com.yang.player.audio.YangCrossfadeMixer
import com.yang.player.audio.YinConnector
import com.yang.player.online.OnlinePlayback

/**
 * Dual-deck PCM crossfade coordinator ("SilkBlend") supporting YouTube streams and local audio.
 * Captures the outgoing deck into YangCrossfadeMixer upstream of YinAudioSink so Yin Control
 * and Yang Hi-Fi DSP stay continuously active without glitches or bypassed effects.
 */
@UnstableApi
class YangCrossfadeEngine(
    context: Context,
    private val primary: ExoPlayer,
    private val mixer: YangCrossfadeMixer,
    private val isDsdItem: (MediaItem?) -> Boolean
) {
    private val tag = "YangCrossfade"
    private val appContext = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private val store = CrossfadeStore.get(appContext)
    private val yinConnector = YinConnector.get(appContext)

    private var outgoingDeck: ExoPlayer? = null
    private var released = false
    private var internalTransition = false

    private var lastTrackedId: String? = null
    private var prefetchedForId: String? = null
    private var armedForId: String? = null
    private var armedTriggerPosMs: Long = C.TIME_UNSET

    private var fadeActive = false
    private var fadeStartUptimeMs = 0L
    private var fadeDurationMs = 0L
    private var fadeCurve = CrossfadeCurve.SILK_BLEND
    private var incomingFadeStartMs = -1L
    private var lastCrossfadeStartedMs = 0L
    private var lastCrossfadeFinishedMs = 0L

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

    private val primaryListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (released) return
            if (isPlaying) {
                scheduleMonitor(MONITOR_SLOW_MS)
            } else if (!internalTransition && !primary.playWhenReady) {
                cancelActiveFade("paused")
                disarmOutgoing()
                stopMonitor()
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (released) return
            if (playbackState == Player.STATE_IDLE || playbackState == Player.STATE_ENDED) {
                cancelActiveFade("state=$playbackState")
                disarmOutgoing()
                stopMonitor()
            } else if (primary.isPlaying) {
                scheduleMonitor(MONITOR_SLOW_MS)
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (released || internalTransition) return
            val newId = mediaItem?.mediaId
            if (newId != lastTrackedId) {
                lastTrackedId = newId
                prefetchedForId = null
                armedForId = null
                armedTriggerPosMs = C.TIME_UNSET
            }
            if (fadeActive && reason != Player.MEDIA_ITEM_TRANSITION_REASON_SEEK) {
                cancelActiveFade("externalTransition")
            }
            scheduleMonitor(MONITOR_SLOW_MS)
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int
        ) {
            if (released || internalTransition) return
            if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                if (fadeActive) cancelActiveFade("userSeek")
                disarmOutgoing()
                scheduleMonitor(MONITOR_SLOW_MS)
            }
        }
    }

    init {
        primary.addListener(primaryListener)
        if (primary.isPlaying) scheduleMonitor(MONITOR_SLOW_MS)
    }

    /** Attempts a smooth manual-skip crossfade when jumping between tracks. Returns true if handled. */
    fun tryManualCrossfade(targetIndex: Int, positionMs: Long): Boolean {
        if (released) return false
        val config = store.current()
        if (!config.enabled || !config.manualSkipFade) return false
        if (!primary.isPlaying) return false
        if (targetIndex !in 0 until primary.mediaItemCount) return false
        val currentIdx = primary.currentMediaItemIndex
        if (targetIndex == currentIdx) return false

        val currentItem = primary.currentMediaItem ?: return false
        val targetItem = primary.getMediaItemAt(targetIndex)
        if (!canCrossfade(config, currentItem, targetItem)) return false

        val startPosMs = primary.currentPosition.coerceAtLeast(0L)
        if (startPosMs < 500L) return false

        cancelActiveFade("restartManual")
        return startCrossfade(
            outgoingItem = currentItem,
            outgoingStartPosMs = startPosMs,
            targetIndex = targetIndex,
            targetPositionMs = positionMs.coerceAtLeast(0L),
            durationMs = MANUAL_SKIP_FADE_MS,
            curve = config.curve,
            alreadyArmed = false
        )
    }

    fun release() {
        if (released) return
        released = true
        stopMonitor()
        handler.removeCallbacks(fadeTickRunnable)
        fadeActive = false
        mixer.endCrossfade()
        primary.removeListener(primaryListener)
        outgoingDeck?.let {
            runCatching {
                it.stop()
                it.clearMediaItems()
                it.release()
            }
        }
        outgoingDeck = null
    }

    private fun canCrossfade(
        config: CrossfadeConfig,
        currentItem: MediaItem?,
        nextItem: MediaItem?
    ): Boolean {
        if (!config.enabled) return false
        if (currentItem == null || nextItem == null) return false
        if (isDsdItem(currentItem) || isDsdItem(nextItem)) return false
        // DoP bypasses PCM decoding completely; normal and Direct HAL streams mix cleanly in PCM.
        if (yinConnector.state.value.dopActive) return false
        return true
    }

    private fun stepMonitor(): Long {
        if (released || !primary.isPlaying || fadeActive) return 0L
        val config = store.current()
        if (!config.enabled) {
            disarmOutgoing()
            return MONITOR_SLOW_MS
        }
        if (primary.repeatMode == Player.REPEAT_MODE_ONE) return MONITOR_SLOW_MS

        val nextIdx = primary.nextMediaItemIndex
        if (nextIdx == C.INDEX_UNSET || nextIdx !in 0 until primary.mediaItemCount) return MONITOR_SLOW_MS

        val currentItem = primary.currentMediaItem ?: return MONITOR_SLOW_MS
        val nextItem = primary.getMediaItemAt(nextIdx)
        if (!canCrossfade(config, currentItem, nextItem)) return MONITOR_SLOW_MS

        val durationMs = primary.duration
        if (durationMs == C.TIME_UNSET || durationMs <= 0L) return MONITOR_SLOW_MS

        val effectiveMs = CrossfadeStore.effectiveDurationMs(config.durationMs, durationMs)
        if (effectiveMs <= 0L) return MONITOR_SLOW_MS

        // Cooldown guard: ignore stale clock/position samples right after switching to a new track.
        val nowMs = SystemClock.uptimeMillis()
        if (nowMs - lastCrossfadeStartedMs < TRANSITION_COOLDOWN_MS
            || nowMs - lastCrossfadeFinishedMs < TRANSITION_COOLDOWN_MS
        ) {
            return MONITOR_SLOW_MS
        }

        val posMs = primary.currentPosition.coerceAtLeast(0L)
        val remainingMs = (durationMs - posMs).coerceAtLeast(0L)
        val trackKey = currentItem.mediaId.ifEmpty { posMs.toString() }

        // Stage 1: pre-resolve & pre-buffer upcoming YouTube stream ~16s before fade point.
        if (remainingMs <= effectiveMs + PREFETCH_LEAD_MS && prefetchedForId != trackKey) {
            prefetchedForId = trackKey
            val nextUri = itemUri(nextItem)
            if (nextUri != null && nextUri.startsWith("yangyoutube://")) {
                OnlinePlayback.prefetch(appContext, nextUri, YOUTUBE_PREFETCH_BYTES)
            }
        }

        val triggerPos = (durationMs - effectiveMs).coerceAtLeast(0L)

        // Disarm if user scrubbed well behind trigger window.
        if (armedForId == trackKey && posMs + 6_500L < triggerPos) {
            disarmOutgoing()
        }

        // Stage 2: pre-decode ~1.5s of Track 1 starting at exact triggerPos + output lead BEFORE trigger arrives.
        if (remainingMs <= effectiveMs + PREARM_LEAD_MS && armedForId != trackKey) {
            armOutgoing(currentItem, trackKey, triggerPos)
        }

        // Stage 3: trigger SilkBlend crossfade right at duration - effectiveMs.
        if (posMs >= triggerPos && posMs >= MIN_POS_FOR_AUTO_FADE_MS) {
            val isArmedAtTrigger = armedForId == trackKey && armedTriggerPosMs == triggerPos
            val started = startCrossfade(
                outgoingItem = currentItem,
                outgoingStartPosMs = posMs,
                targetIndex = nextIdx,
                targetPositionMs = 0L,
                durationMs = effectiveMs,
                curve = config.curve,
                alreadyArmed = isArmedAtTrigger
            )
            if (started) return 0L
        }

        val msUntilTrigger = triggerPos - posMs
        return if (msUntilTrigger <= 1_500L) MONITOR_FAST_MS else MONITOR_SLOW_MS
    }

    private fun armOutgoing(item: MediaItem, trackKey: String, triggerPosMs: Long) {
        val deck = ensureOutgoingDeck()
        armedForId = trackKey
        armedTriggerPosMs = triggerPosMs
        val captureStartMs = triggerPosMs + OUTPUT_PIPELINE_LEAD_MS
        val preSeekMs = (captureStartMs - 1_500L).coerceAtLeast(0L)
        mixer.resetOutgoing()
        mixer.captureTargetUs = captureStartMs * 1_000L
        runCatching {
            deck.setMediaItem(cleanMediaItem(item), preSeekMs)
            deck.prepare()
            // CaptureAudioSink discards keyframe pre-roll before captureStartMs and buffers 1.5s ahead.
            deck.playWhenReady = true
        }.onFailure {
            Log.w(tag, "Pre-arm failed: ${it.message}")
            armedForId = null
            armedTriggerPosMs = C.TIME_UNSET
            mixer.captureTargetUs = C.TIME_UNSET
        }
    }

    private fun startCrossfade(
        outgoingItem: MediaItem,
        outgoingStartPosMs: Long,
        targetIndex: Int,
        targetPositionMs: Long,
        durationMs: Long,
        curve: CrossfadeCurve,
        alreadyArmed: Boolean
    ): Boolean {
        val deck = ensureOutgoingDeck()
        return try {
            val prevArmedTrigger = armedTriggerPosMs
            if (alreadyArmed && mixer.bufferedMs() >= 80L) {
                val overshootMs = (outgoingStartPosMs - prevArmedTrigger).coerceIn(0L, 400L)
                if (overshootMs > 15L) {
                    mixer.discardOutgoingMs(overshootMs)
                }
                deck.playWhenReady = true
            } else {
                val captureStartMs = outgoingStartPosMs + OUTPUT_PIPELINE_LEAD_MS
                val preSeekMs = (captureStartMs - 500L).coerceAtLeast(0L)
                mixer.resetOutgoing()
                mixer.captureTargetUs = captureStartMs * 1_000L
                deck.setMediaItem(cleanMediaItem(outgoingItem), preSeekMs)
                deck.prepare()
                deck.playWhenReady = true
            }

            armedForId = null
            armedTriggerPosMs = C.TIME_UNSET
            prefetchedForId = null
            lastCrossfadeStartedMs = SystemClock.uptimeMillis()

            // Arm the upstream PCM mixer BEFORE seeking primary so flush() preserves Yin/Hi-Fi!
            mixer.beginCrossfade()

            internalTransition = true
            try {
                primary.volume = 1f
                primary.seekTo(targetIndex, targetPositionMs)
                primary.playWhenReady = true
                lastTrackedId = primary.getMediaItemAt(targetIndex).mediaId
            } finally {
                internalTransition = false
            }

            fadeActive = true
            fadeStartUptimeMs = SystemClock.uptimeMillis()
            fadeDurationMs = durationMs.coerceAtLeast(1_000L)
            fadeCurve = curve
            incomingFadeStartMs = -1L

            handler.removeCallbacks(fadeTickRunnable)
            handler.post(fadeTickRunnable)
            true
        } catch (error: Throwable) {
            Log.w(tag, "Unable to start crossfade: ${error.message}")
            cancelActiveFade("startError")
            false
        }
    }

    private fun stepFade(): Boolean {
        val deck = outgoingDeck
        if (!fadeActive || deck == null) {
            finishFade()
            return false
        }
        val now = SystemClock.uptimeMillis()
        val elapsedOut = (now - fadeStartUptimeMs).coerceAtLeast(0L)
        val outProgress = (elapsedOut.toFloat() / fadeDurationMs.toFloat()).coerceIn(0f, 1f)

        // Start incoming ramp once Track 2 actually delivers its first PCM frame into PrimaryMixingAudioSink.
        if (incomingFadeStartMs < 0L) {
            val ready = !mixer.primarySwitching && primary.playbackState == Player.STATE_READY && primary.isPlaying
            val timedOut = elapsedOut >= MAX_INCOMING_WAIT_MS
            if (ready || timedOut) {
                incomingFadeStartMs = now
            }
        }
        val inProgress = if (incomingFadeStartMs < 0L) {
            0f
        } else {
            ((now - incomingFadeStartMs).toFloat() / fadeDurationMs.toFloat()).coerceIn(0f, 1f)
        }

        val (outGain, _) = CrossfadeStore.computeGains(outProgress, fadeCurve)
        val (_, inGain) = CrossfadeStore.computeGains(inProgress, fadeCurve)
        mixer.updateGains(outGain, inGain)

        if (outProgress >= 1f && inProgress >= 1f) {
            finishFade()
            return false
        }
        return true
    }

    private fun finishFade() {
        fadeActive = false
        lastCrossfadeFinishedMs = SystemClock.uptimeMillis()
        handler.removeCallbacks(fadeTickRunnable)
        mixer.endCrossfade()
        disarmOutgoing()
        if (primary.isPlaying) scheduleMonitor(MONITOR_SLOW_MS)
    }

    private fun cancelActiveFade(reason: String) {
        if (!fadeActive && !mixer.active) return
        Log.d(tag, "Cancelling crossfade ($reason)")
        fadeActive = false
        handler.removeCallbacks(fadeTickRunnable)
        mixer.endCrossfade()
        disarmOutgoing()
    }

    private fun disarmOutgoing() {
        armedForId = null
        armedTriggerPosMs = C.TIME_UNSET
        mixer.resetOutgoing()
        outgoingDeck?.let {
            runCatching {
                it.playWhenReady = false
                it.stop()
                it.clearMediaItems()
            }
        }
    }

    private fun ensureOutgoingDeck(): ExoPlayer {
        outgoingDeck?.let { return it }
        val renderers = object : DefaultRenderersFactory(appContext) {
            init {
                setEnableDecoderFallback(true)
                setExtensionRendererMode(EXTENSION_RENDERER_MODE_ON)
            }

            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): AudioSink = CaptureAudioSink(mixer)
        }
        val audioAttrs = AudioAttributes.Builder()
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .setUsage(C.USAGE_MEDIA)
            .build()
        return ExoPlayer.Builder(appContext, renderers)
            .setLoadControl(
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(4_000, 15_000, 500, 1_000)
                    .build()
            )
            .setMediaSourceFactory(
                DefaultMediaSourceFactory(appContext).setDataSourceFactory(OnlinePlayback.factory(appContext))
            )
            .setAudioAttributes(audioAttrs, /* handleAudioFocus = */ false)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build().apply {
                trackSelectionParameters = TrackSelectionParameters.Builder(appContext)
                    .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
                    .build()
                outgoingDeck = this
            }
    }

    private fun cleanMediaItem(item: MediaItem): MediaItem {
        val uri = item.localConfiguration?.uri
            ?: item.requestMetadata.mediaUri
            ?: item.mediaMetadata.extras?.getString("yangUri")?.let(android.net.Uri::parse)
        return if (uri != null && item.localConfiguration?.uri != uri) {
            item.buildUpon().setUri(uri).build()
        } else {
            item
        }
    }

    private fun itemUri(item: MediaItem): String? =
        item.localConfiguration?.uri?.toString()
            ?: item.requestMetadata.mediaUri?.toString()
            ?: item.mediaMetadata.extras?.getString("yangUri")

    private fun scheduleMonitor(delayMs: Long) {
        handler.removeCallbacks(pollRunnable)
        if (!released && !fadeActive && primary.isPlaying) {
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
        private const val PREARM_LEAD_MS = 4_500L
        private const val MAX_INCOMING_WAIT_MS = 2_500L
        private const val MANUAL_SKIP_FADE_MS = 1_800L
        private const val YOUTUBE_PREFETCH_BYTES = 512L * 1024L
        private const val OUTPUT_PIPELINE_LEAD_MS = 180L
        private const val TRANSITION_COOLDOWN_MS = 6_000L
        private const val MIN_POS_FOR_AUTO_FADE_MS = 3_000L
    }
}
