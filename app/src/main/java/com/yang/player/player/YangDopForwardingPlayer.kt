package com.yang.player.player

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.yang.player.audio.AudioEngineStore
import com.yang.player.audio.AudioRoute
import com.yang.player.audio.CrossfadeStore
import com.yang.player.audio.YangCrossfadeBus
import com.yang.player.audio.YinConnector
import com.yang.player.audio.YinDopChannel
import com.yang.player.crossmix.CrossmixRole
import com.yang.player.crossmix.TransportEffect
import com.yang.player.data.DsdHeaderParser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Intercepts DSD (.dsf/.dff) MediaItems at the service Player boundary so they play natively
 * through Yin Control over DoP while wrapping `SwappableExoPlayer` for seamless dual-player
 * crossfades, unified service-level audio focus, and noisy-headphone handling across all decks.
 */
@UnstableApi
class YangDopForwardingPlayer(
    private val context: Context,
    private val swappable: SwappableExoPlayer,
    private val crossfadeBus: YangCrossfadeBus? = null,
    private val crossfade: YangCrossfadeEngine? = null,
    private val onSourceChanged: ((Bundle) -> Unit)? = null
) : ForwardingPlayer(swappable) {

    private val exoPlayer: ExoPlayer
        get() = swappable.current

    private val tag = "YangDopPlayer"
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val connector = YinConnector.get(appContext)
    private val audioEngine = AudioEngineStore.get(appContext)
    private val crossfadeStore = CrossfadeStore.get(appContext)
    private val audioManager = appContext.getSystemService(AudioManager::class.java)
    private val listeners = CopyOnWriteArraySet<Player.Listener>()

    @Volatile private var dopActive = false
    @Volatile private var dopPlaybackState = Player.STATE_IDLE
    @Volatile private var dopPlayWhenReady = false
    @Volatile private var dopPlaying = false
    @Volatile private var dopPositionMs = 0L
    @Volatile private var dopDurationMs = C.TIME_UNSET
    @Volatile private var dopError: PlaybackException? = null
    @Volatile private var pendingStartPosMs = 0L
    @Volatile private var activeChannel: YinDopChannel? = null
    @Volatile private var openingJob: Job? = null
    @Volatile private var pollJob: Job? = null
    @Volatile private var pausedByTransientFocus = false
    @Volatile private var pendingTransportPause = false
    @Volatile private var ducked = false
    @Volatile private var released = false

    private var focusRequest: AudioFocusRequest? = null
    private val noisyFilter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
    private var noisyRegistered = false

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent?) {
            if (AudioManager.ACTION_AUDIO_BECOMING_NOISY != intent?.action) return
            pendingTransportPause = false
            crossfadeBus?.cancelTransportMove()
            if (dopActive) {
                Log.i(tag, "AUDIO_BECOMING_NOISY -> pausing DoP cleanly")
                pause()
            } else if (exoPlayer.playWhenReady) {
                Log.i(tag, "AUDIO_BECOMING_NOISY -> pausing playback cleanly")
                exoPlayer.playWhenReady = false
                abandonMediaAudioFocus()
            }
        }
    }

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                pausedByTransientFocus = false
                pendingTransportPause = false
                crossfadeBus?.cancelTransportMove()
                ducked = false
                crossfadeBus?.setMasterVolume(1f)
                if (dopActive) {
                    pause()
                } else {
                    exoPlayer.playWhenReady = false
                    abandonMediaAudioFocus()
                }
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                if (dopActive) {
                    if (dopPlayWhenReady) {
                        pausedByTransientFocus = true
                        pauseInternal(keepTransientFlag = true)
                    }
                } else if (exoPlayer.playWhenReady) {
                    pausedByTransientFocus = true
                    exoPlayer.playWhenReady = false
                }
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                if (dopActive) {
                    // Never duck DoP bits; pause cleanly instead.
                    if (dopPlayWhenReady) {
                        pausedByTransientFocus = true
                        pauseInternal(keepTransientFlag = true)
                    }
                } else {
                    ducked = true
                    crossfadeBus?.setMasterVolume(DUCK_VOLUME)
                }
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                if (ducked) {
                    ducked = false
                    crossfadeBus?.setMasterVolume(1f)
                }
                if (pausedByTransientFocus) {
                    scope.launch {
                        delay(350L)
                        if (pausedByTransientFocus && !released) {
                            pausedByTransientFocus = false
                            if (dopActive) play() else setPlayWhenReady(true)
                        }
                    }
                }
            }
        }
    }

    private val exoBridge = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (dopActive) {
                val relevant = events.containsAny(
                    Player.EVENT_TIMELINE_CHANGED,
                    Player.EVENT_REPEAT_MODE_CHANGED,
                    Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
                    Player.EVENT_MEDIA_METADATA_CHANGED,
                    Player.EVENT_PLAYLIST_METADATA_CHANGED
                )
                if (!relevant) return
            }
            listeners.forEach { it.onEvents(this@YangDopForwardingPlayer, events) }
        }

        override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
            listeners.forEach { it.onTimelineChanged(timeline, reason) }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (!dopActive) listeners.forEach { it.onMediaItemTransition(mediaItem, reason) }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (!dopActive) {
                if (playbackState == Player.STATE_ENDED) {
                    abandonMediaAudioFocus()
                }
                listeners.forEach { it.onPlaybackStateChanged(playbackState) }
            }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (!dopActive) listeners.forEach { it.onPlayWhenReadyChanged(playWhenReady, reason) }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (!dopActive) listeners.forEach { it.onIsPlayingChanged(isPlaying) }
        }

        override fun onIsLoadingChanged(isLoading: Boolean) {
            if (!dopActive) listeners.forEach { it.onIsLoadingChanged(isLoading) }
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            listeners.forEach { it.onRepeatModeChanged(repeatMode) }
        }

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            listeners.forEach { it.onShuffleModeEnabledChanged(shuffleModeEnabled) }
        }

        override fun onPlayerError(error: PlaybackException) {
            if (!dopActive) listeners.forEach { it.onPlayerError(error) }
        }

        override fun onMediaMetadataChanged(mediaMetadata: androidx.media3.common.MediaMetadata) {
            listeners.forEach { it.onMediaMetadataChanged(mediaMetadata) }
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int
        ) {
            if (!dopActive) listeners.forEach { it.onPositionDiscontinuity(oldPosition, newPosition, reason) }
        }
    }

    init {
        swappable.addListener(exoBridge)
        registerNoisyReceiver()
    }

    private fun registerNoisyReceiver() {
        if (noisyRegistered) return
        noisyRegistered = true
        runCatching {
            ContextCompat.registerReceiver(appContext, noisyReceiver, noisyFilter, ContextCompat.RECEIVER_NOT_EXPORTED)
        }
    }

    override fun addListener(listener: Player.Listener) {
        listeners.add(listener)
    }

    override fun removeListener(listener: Player.Listener) {
        listeners.remove(listener)
    }

    private fun isWiredHeadphonesConnected(): Boolean {
        if (audioEngine.route.value == AudioRoute.WIRED) return true
        return audioManager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)?.any {
            it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES || it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET
        } == true
    }

    internal fun isDsdItem(item: MediaItem?): Boolean {
        if (item == null) return false
        val extras = item.mediaMetadata.extras
        if (extras?.getString("yangFormat") == "DSD" || extras?.getString("sourceCodec") == "DSD") return true
        val uriStr = extras?.getString("yangUri") ?: item.localConfiguration?.uri?.toString() ?: ""
        val pathStr = extras?.getString("yangPath") ?: ""
        return uriStr.substringBefore('?').lowercase().let { it.endsWith(".dsf") || it.endsWith(".dff") } ||
            pathStr.lowercase().let { it.endsWith(".dsf") || it.endsWith(".dff") }
    }

    private fun shouldUseDop(item: MediaItem?): Boolean {
        return isDsdItem(item) && connector.canOpenDop() && isWiredHeadphonesConnected()
    }

    private fun resolveUri(item: MediaItem): Uri? {
        val extras = item.mediaMetadata.extras
        val raw = item.localConfiguration?.uri?.toString()
            ?: item.requestMetadata.mediaUri?.toString()
            ?: extras?.getString("yangUri")
            ?: return null
        return Uri.parse(raw)
    }

    private fun buildSourceBundle(item: MediaItem, dsdRateHz: Int): Bundle {
        val meta = item.mediaMetadata
        val src = Bundle(meta.extras ?: Bundle())
        src.putString("sourceId", item.mediaId)
        src.putString("sourceTitle", meta.title?.toString().orEmpty())
        src.putString("sourceCodec", if (dsdRateHz >= 5644800) "DSD128" else "DSD64")
        src.putInt("sourceRate", dsdRateHz)
        src.putInt("sourceBits", 1)
        return src
    }

    private fun openReadFd(item: MediaItem): ParcelFileDescriptor {
        val uri = resolveUri(item) ?: throw java.io.IOException("URI DSD no disponible")
        if ("file".equals(uri.scheme, ignoreCase = true) && !uri.path.isNullOrBlank()) {
            return ParcelFileDescriptor.open(File(uri.path!!), ParcelFileDescriptor.MODE_READ_ONLY)
        }
        appContext.contentResolver.openFileDescriptor(uri, "r")?.let { return it }
        val fallbackPath = item.mediaMetadata.extras?.getString("yangPath")?.takeIf { it.isNotBlank() }
        if (fallbackPath != null) {
            return ParcelFileDescriptor.open(File(fallbackPath), ParcelFileDescriptor.MODE_READ_ONLY)
        }
        throw java.io.IOException("No se pudo abrir el archivo DSD")
    }

    private fun requestMediaAudioFocus(): Boolean {
        val mgr = audioManager ?: return true
        val req = focusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setWillPauseWhenDucked(false)
            .setOnAudioFocusChangeListener(focusListener, mainHandler)
            .build()
            .also { focusRequest = it }
        return mgr.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    private fun abandonMediaAudioFocus() {
        focusRequest?.let { req -> runCatching { audioManager?.abandonAudioFocusRequest(req) } }
    }

    private fun enterDopMode(item: MediaItem, startPosMs: Long, wantPlay: Boolean) {
        crossfade?.onExternalReset("enterDopMode")
        stopDopSession(keepFlags = true)
        if (wantPlay && !requestMediaAudioFocus()) {
            dopPlayWhenReady = false
        } else {
            dopPlayWhenReady = wantPlay
        }
        exoPlayer.playWhenReady = false
        exoPlayer.stop()

        dopActive = true
        dopPlaybackState = Player.STATE_BUFFERING
        dopPlaying = false
        dopPositionMs = startPosMs.coerceAtLeast(0L)
        val cachedDur = item.mediaMetadata.extras?.getLong("yangDuration")?.takeIf { it > 0 } ?: C.TIME_UNSET
        dopDurationMs = cachedDur
        dopError = null

        val cachedRate = item.mediaMetadata.extras?.getInt("sourceRate", 0) ?: 0
        val initialBundle = buildSourceBundle(item, if (cachedRate > 0) cachedRate else 5644800)
        connector.updateSource(initialBundle)
        onSourceChanged?.invoke(initialBundle)

        emitStateChanged()

        openingJob = scope.launch {
            try {
                val (channel, dsdRateHz, parsedDurMs) = withContext(Dispatchers.IO) {
                    val uri = resolveUri(item)
                    val info = uri?.let { DsdHeaderParser.parse(appContext, it) }
                    val rate = info?.dsdRateHz ?: cachedRate.takeIf { it > 0 } ?: 5644800
                    val dur = info?.durationMs?.takeIf { it > 0 } ?: cachedDur
                    val src = buildSourceBundle(item, rate)
                    val pfd = openReadFd(item)
                    val ch = connector.openDop(pfd, startPosMs.coerceAtLeast(0L), dopPlayWhenReady, src)
                    Triple(ch, rate, dur)
                }
                if (!isActive || !dopActive || released) {
                    withContext(Dispatchers.IO) { channel.close() }
                    return@launch
                }
                activeChannel = channel
                val confirmedDur = channel.durationMs.takeIf { it > 0 } ?: parsedDurMs
                if (confirmedDur > 0) dopDurationMs = confirmedDur
                val src = buildSourceBundle(item, dsdRateHz)
                connector.updateSource(src)
                onSourceChanged?.invoke(src)

                dopPlaybackState = Player.STATE_READY
                dopPlaying = dopPlayWhenReady
                emitStateChanged()
                startDopPolling(channel, item)
            } catch (err: Exception) {
                if (!isActive || !dopActive || released) return@launch
                Log.w(tag, "Error iniciando DoP para ${item.mediaMetadata.title}: ${err.message}")
                fallbackToExo(item, dopPositionMs, dopPlayWhenReady)
            }
        }
    }

    private fun startDopPolling(channel: YinDopChannel, item: MediaItem) {
        pollJob?.cancel()
        pollJob = scope.launch {
            while (isActive && dopActive && activeChannel === channel && !released) {
                delay(250L)
                val status = try {
                    withContext(Dispatchers.IO) { channel.status() }
                } catch (err: Exception) {
                    if (isActive && dopActive) {
                        Log.w(tag, "Sesión DoP interrumpida: ${err.message}")
                        dopError = PlaybackException(
                            err.message ?: "Se detuvo la salida DoP",
                            err,
                            PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED
                        )
                        dopPlaying = false
                        dopPlayWhenReady = false
                        dopPlaybackState = Player.STATE_IDLE
                        stopDopSession(keepFlags = true)
                        abandonMediaAudioFocus()
                        listeners.forEach { it.onPlayerError(dopError!!) }
                        emitStateChanged()
                    }
                    break
                }

                val posMs = (status.getLong("positionUs", dopPositionMs * 1000L) / 1000L).coerceAtLeast(0L)
                val durMs = (status.getLong("durationUs", 0L) / 1000L).takeIf { it > 0 } ?: dopDurationMs
                if (durMs > 0) dopDurationMs = durMs
                dopPositionMs = if (dopDurationMs > 0) posMs.coerceAtMost(dopDurationMs) else posMs

                val nowPlaying = status.getBoolean("playing", dopPlayWhenReady) && !status.getBoolean("drained", false)
                if (nowPlaying != dopPlaying) {
                    dopPlaying = nowPlaying
                    emitStateChanged()
                }

                if (status.getBoolean("drained", false)) {
                    handleDopTrackEnded(item)
                    break
                }
            }
        }
    }

    private fun handleDopTrackEnded(finishedItem: MediaItem) {
        if (!dopActive) return
        if (exoPlayer.repeatMode == Player.REPEAT_MODE_ONE) {
            seekTo(0L)
            return
        }
        val nextIndex = exoPlayer.nextMediaItemIndex
        if (nextIndex != C.INDEX_UNSET) {
            transitionToIndex(nextIndex, 0L, Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
        } else {
            dopPlaying = false
            dopPlayWhenReady = false
            dopPlaybackState = Player.STATE_ENDED
            dopPositionMs = dopDurationMs.takeIf { it > 0 } ?: dopPositionMs
            abandonMediaAudioFocus()
            emitStateChanged()
        }
    }

    private fun fallbackToExo(item: MediaItem, positionMs: Long, playNow: Boolean) {
        Log.i(tag, "Fallback PCM ExoPlayer para ${item.mediaMetadata.title} @ ${positionMs}ms")
        stopDopSession(keepFlags = false)
        val idx = exoPlayer.currentMediaItemIndex.takeIf { it != C.INDEX_UNSET } ?: 0
        exoPlayer.seekTo(idx, positionMs.coerceAtLeast(0L))
        if (playNow && requestMediaAudioFocus()) {
            crossfadeBus?.setMasterVolume(1f)
            exoPlayer.playWhenReady = true
            exoPlayer.prepare()
            exoPlayer.play()
        } else {
            exoPlayer.playWhenReady = false
            exoPlayer.prepare()
        }
    }

    private fun stopDopSession(keepFlags: Boolean) {
        openingJob?.cancel(); openingJob = null
        pollJob?.cancel(); pollJob = null
        val ch = activeChannel
        activeChannel = null
        if (ch != null) {
            CoroutineScope(Dispatchers.IO).launch { ch.close() }
        }
        if (!keepFlags) {
            dopActive = false
            dopPlaying = false
            dopPlaybackState = Player.STATE_IDLE
            abandonMediaAudioFocus()
        }
    }

    private fun emitStateChanged() {
        if (released) return
        listeners.forEach { listener ->
            listener.onPlaybackStateChanged(dopPlaybackState)
            listener.onPlayWhenReadyChanged(dopPlayWhenReady, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            listener.onIsPlayingChanged(dopPlaying)
            listener.onEvents(
                this,
                Player.Events(
                    androidx.media3.common.FlagSet.Builder()
                        .addAll(
                            Player.EVENT_PLAYBACK_STATE_CHANGED,
                            Player.EVENT_PLAY_WHEN_READY_CHANGED,
                            Player.EVENT_IS_PLAYING_CHANGED
                        ).build()
                )
            )
        }
    }

    private fun emitPositionDiscontinuity(oldPos: Long, newPos: Long, reason: Int) {
        val idx = exoPlayer.currentMediaItemIndex.coerceAtLeast(0)
        val item = exoPlayer.currentMediaItem
        val oldInfo = Player.PositionInfo(null, idx, item, null, idx, oldPos, oldPos, C.INDEX_UNSET, C.INDEX_UNSET)
        val newInfo = Player.PositionInfo(null, idx, item, null, idx, newPos, newPos, C.INDEX_UNSET, C.INDEX_UNSET)
        listeners.forEach { it.onPositionDiscontinuity(oldInfo, newInfo, reason) }
    }

    private fun transitionToIndex(index: Int, positionMs: Long, reason: Int) {
        crossfade?.onExternalReset("transitionToIndex")
        val safeIdx = index.coerceIn(0, (exoPlayer.mediaItemCount - 1).coerceAtLeast(0))
        val targetItem = if (safeIdx in 0 until exoPlayer.mediaItemCount) exoPlayer.getMediaItemAt(safeIdx) else null
        val wantPlay = dopPlayWhenReady || exoPlayer.playWhenReady
        stopDopSession(keepFlags = false)
        exoPlayer.seekTo(safeIdx, positionMs.coerceAtLeast(0L))
        if (targetItem != null && shouldUseDop(targetItem)) {
            enterDopMode(targetItem, positionMs.coerceAtLeast(0L), wantPlay)
            listeners.forEach { it.onMediaItemTransition(targetItem, reason) }
        } else {
            val granted = if (wantPlay) requestMediaAudioFocus() else false
            if (granted) {
                ducked = false
                crossfadeBus?.setMasterVolume(1f)
            }
            exoPlayer.playWhenReady = granted
            exoPlayer.prepare()
            if (granted) exoPlayer.play()
        }
    }

    // --- Overridden Player API ---

    override fun getAvailableCommands(): Player.Commands {
        return super.getAvailableCommands().buildUpon()
            .addAll(
                Player.COMMAND_PLAY_PAUSE,
                Player.COMMAND_PREPARE,
                Player.COMMAND_STOP,
                Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                Player.COMMAND_SEEK_BACK,
                Player.COMMAND_SEEK_FORWARD,
                Player.COMMAND_SEEK_TO_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_NEXT,
                Player.COMMAND_SEEK_TO_PREVIOUS
            ).build()
    }

    override fun setMediaItems(mediaItems: MutableList<MediaItem>) {
        crossfade?.onExternalReset("setMediaItems")
        stopDopSession(keepFlags = false)
        pendingStartPosMs = 0L
        super.setMediaItems(mediaItems)
    }

    override fun setMediaItems(mediaItems: MutableList<MediaItem>, resetPosition: Boolean) {
        pendingTransportPause = false
        crossfadeBus?.cancelTransportMove()
        crossfade?.onExternalReset("setMediaItems")
        stopDopSession(keepFlags = false)
        pendingStartPosMs = 0L
        super.setMediaItems(mediaItems, resetPosition)
    }

    override fun setMediaItems(mediaItems: MutableList<MediaItem>, startIndex: Int, startPositionMs: Long) {
        pendingTransportPause = false
        crossfadeBus?.cancelTransportMove()
        crossfade?.onExternalReset("setMediaItems")
        stopDopSession(keepFlags = false)
        pendingStartPosMs = if (startPositionMs == C.TIME_UNSET || startPositionMs < 0L) 0L else startPositionMs
        super.setMediaItems(mediaItems, startIndex, startPositionMs)
    }

    override fun clearMediaItems() {
        crossfade?.onExternalReset("clearMediaItems")
        stopDopSession(keepFlags = false)
        pendingStartPosMs = 0L
        super.clearMediaItems()
    }

    override fun prepare() {
        val item = exoPlayer.currentMediaItem
        if (item != null && shouldUseDop(item)) {
            val pos = pendingStartPosMs.takeIf { it > 0L } ?: exoPlayer.currentPosition.coerceAtLeast(0L)
            enterDopMode(item, pos, dopPlayWhenReady || exoPlayer.playWhenReady)
        } else {
            stopDopSession(keepFlags = false)
            super.prepare()
        }
    }

    override fun play() {
        setPlayWhenReady(true)
    }

    override fun pause() {
        setPlayWhenReady(false)
    }

    private fun pauseInternal(keepTransientFlag: Boolean) {
        if (!keepTransientFlag) pausedByTransientFocus = false
        dopPlayWhenReady = false
        dopPlaying = false
        val ch = activeChannel
        if (ch != null) {
            scope.launch(Dispatchers.IO) { runCatching { ch.state(false) } }
        }
        emitStateChanged()
    }

    override fun setPlayWhenReady(playWhenReady: Boolean) {
        val item = exoPlayer.currentMediaItem
        if (dopActive || (item != null && shouldUseDop(item))) {
            if (!dopActive && item != null) {
                val pos = pendingStartPosMs.takeIf { it > 0L } ?: exoPlayer.currentPosition.coerceAtLeast(0L)
                enterDopMode(item, pos, playWhenReady)
                return
            }
            if (playWhenReady) {
                pausedByTransientFocus = false
                if (activeChannel == null && openingJob == null && item != null) {
                    enterDopMode(item, dopPositionMs, true)
                    return
                }
                if (!requestMediaAudioFocus()) {
                    dopPlayWhenReady = false
                    dopPlaying = false
                    emitStateChanged()
                    return
                }
                if (dopPlaybackState == Player.STATE_ENDED) {
                    seekTo(0L)
                }
                dopPlayWhenReady = true
                dopPlaying = activeChannel != null && dopPlaybackState == Player.STATE_READY
                val ch = activeChannel
                if (ch != null) {
                    scope.launch(Dispatchers.IO) { runCatching { ch.state(true) } }
                }
                emitStateChanged()
            } else {
                abandonMediaAudioFocus()
                pauseInternal(keepTransientFlag = false)
            }
        } else {
            val cfg = crossfadeStore.current()
            val effect = cfg.transportEffect
            val bus = crossfadeBus
            if (playWhenReady) {
                pausedByTransientFocus = false
                pendingTransportPause = false
                if (!requestMediaAudioFocus()) {
                    bus?.cancelTransportMove()
                    super.setPlayWhenReady(false)
                    return
                }
                ducked = false
                bus?.setMasterVolume(1f)
                if (effect != TransportEffect.OFF && bus != null && !bus.crossfadeActive) {
                    bus.beginTransportMove(effect, CrossmixRole.Incoming, cfg.transportDurationMs)
                } else {
                    bus?.cancelTransportMove()
                }
                super.setPlayWhenReady(true)
            } else {
                pausedByTransientFocus = false
                ducked = false
                if (effect != TransportEffect.OFF && bus != null && !bus.crossfadeActive && exoPlayer.isPlaying && !pendingTransportPause) {
                    pendingTransportPause = true
                    bus.beginTransportMove(effect, CrossmixRole.Outgoing, cfg.transportDurationMs) {
                        mainHandler.post {
                            if (pendingTransportPause && !released) {
                                pendingTransportPause = false
                                abandonMediaAudioFocus()
                                bus.setMasterVolume(1f)
                                super.setPlayWhenReady(false)
                            }
                        }
                    }
                } else {
                    pendingTransportPause = false
                    bus?.cancelTransportMove()
                    abandonMediaAudioFocus()
                    bus?.setMasterVolume(1f)
                    super.setPlayWhenReady(false)
                }
            }
        }
    }

    override fun stop() {
        pendingTransportPause = false
        crossfadeBus?.cancelTransportMove()
        crossfade?.onExternalReset("stop")
        pausedByTransientFocus = false
        ducked = false
        crossfadeBus?.setMasterVolume(1f)
        abandonMediaAudioFocus()
        if (dopActive) {
            stopDopSession(keepFlags = false)
            exoPlayer.stop()
            emitStateChanged()
        } else {
            super.stop()
        }
    }

    override fun seekTo(positionMs: Long) {
        pendingTransportPause = false
        crossfadeBus?.cancelTransportMove()
        if (dopActive) {
            val dur = duration
            val target = if (dur > 0) positionMs.coerceIn(0L, dur) else positionMs.coerceAtLeast(0L)
            val old = dopPositionMs
            dopPositionMs = target
            if (dopPlaybackState == Player.STATE_ENDED) dopPlaybackState = Player.STATE_READY
            pendingStartPosMs = target
            emitPositionDiscontinuity(old, target, Player.DISCONTINUITY_REASON_SEEK)
            val ch = activeChannel
            if (ch != null) {
                scope.launch(Dispatchers.IO) { runCatching { ch.seek(target) } }
            }
        } else {
            super.seekTo(positionMs)
        }
    }

    override fun seekToDefaultPosition(mediaItemIndex: Int) {
        seekTo(mediaItemIndex, 0L)
    }

    override fun seekTo(mediaItemIndex: Int, positionMs: Long) {
        if (dopActive || (mediaItemIndex in 0 until exoPlayer.mediaItemCount && shouldUseDop(exoPlayer.getMediaItemAt(mediaItemIndex)))) {
            transitionToIndex(mediaItemIndex, positionMs, Player.MEDIA_ITEM_TRANSITION_REASON_SEEK)
        } else if (crossfade?.tryManualCrossfade(mediaItemIndex, positionMs) == true) {
            return
        } else {
            crossfade?.onExternalReset("plainSeekToIndex")
            super.seekTo(mediaItemIndex, positionMs)
        }
    }

    override fun seekToNextMediaItem() {
        val nextIdx = exoPlayer.nextMediaItemIndex
        if (dopActive && nextIdx != C.INDEX_UNSET) {
            transitionToIndex(nextIdx, 0L, Player.MEDIA_ITEM_TRANSITION_REASON_SEEK)
        } else if (dopActive) {
            // No next item
        } else if (nextIdx != C.INDEX_UNSET && !shouldUseDop(exoPlayer.getMediaItemAt(nextIdx))
            && crossfade?.tryManualCrossfade(nextIdx, 0L) == true) {
            return
        } else {
            crossfade?.onExternalReset("plainSkipNext")
            super.seekToNextMediaItem()
        }
    }

    override fun seekToNext() {
        seekToNextMediaItem()
    }

    override fun seekToPreviousMediaItem() {
        val prevIdx = exoPlayer.previousMediaItemIndex
        if (dopActive && prevIdx != C.INDEX_UNSET) {
            transitionToIndex(prevIdx, 0L, Player.MEDIA_ITEM_TRANSITION_REASON_SEEK)
        } else if (!dopActive) {
            if (prevIdx != C.INDEX_UNSET && !shouldUseDop(exoPlayer.getMediaItemAt(prevIdx))
                && crossfade?.tryManualCrossfade(prevIdx, 0L) == true) {
                return
            }
            crossfade?.onExternalReset("plainSkipPrev")
            super.seekToPreviousMediaItem()
        }
    }

    override fun seekToPrevious() {
        if (dopActive) {
            if (currentPosition > maxSeekToPreviousPosition || exoPlayer.previousMediaItemIndex == C.INDEX_UNSET) {
                seekTo(0L)
            } else {
                seekToPreviousMediaItem()
            }
        } else {
            super.seekToPrevious()
        }
    }

    override fun getPlaybackState(): Int = if (dopActive) dopPlaybackState else super.getPlaybackState()
    override fun getPlayWhenReady(): Boolean = if (dopActive) dopPlayWhenReady else super.getPlayWhenReady()
    override fun isPlaying(): Boolean = if (dopActive) dopPlaying else super.isPlaying()
    override fun getCurrentPosition(): Long = if (dopActive) dopPositionMs else super.getCurrentPosition()
    override fun getContentPosition(): Long = if (dopActive) dopPositionMs else super.getContentPosition()
    override fun getDuration(): Long = if (dopActive) dopDurationMs else super.getDuration()
    override fun getPlayerError(): PlaybackException? = if (dopActive) dopError else super.getPlayerError()

    override fun release() {
        released = true
        pendingTransportPause = false
        crossfadeBus?.cancelTransportMove()
        abandonMediaAudioFocus()
        stopDopSession(keepFlags = false)
        if (noisyRegistered) {
            noisyRegistered = false
            runCatching { appContext.unregisterReceiver(noisyReceiver) }
        }
        swappable.removeListener(exoBridge)
        scope.cancel()
        super.release()
    }

    companion object {
        private const val DUCK_VOLUME = 0.25f
    }
}
