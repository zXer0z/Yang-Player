package com.yang.player.player

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import android.view.KeyEvent
import androidx.core.app.NotificationCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.yang.player.online.OnlinePlayback
import com.yang.player.audio.AudioEngineStore
import com.yang.player.audio.YinConnector
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.common.Format
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.yang.player.MainActivity
import com.yang.player.R

@UnstableApi
class YangAudioService : MediaSessionService() {
    private var sessionArtwork: SessionArtworkPublisher? = null

    private var player: ExoPlayer? = null
    private var crossfadeBus: com.yang.player.audio.YangCrossfadeBus? = null
    private var crossfadeEngine: YangCrossfadeEngine? = null
    private var forwardingPlayer: YangDopForwardingPlayer? = null
    private var mediaSession: MediaSession? = null
    private var audioAnalyticsListener: AnalyticsListener? = null
    private lateinit var checkpoint: PlaybackSessionStore
    private var listeningTracker: ServiceListeningTracker? = null
    private val checkpointHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val savePosition = object : Runnable {
        override fun run() {
            forwardingPlayer?.let { if (it.isPlaying) checkpoint.savePosition(it) }
            checkpointHandler.postDelayed(this, 3000)
        }
    }
    companion object {
        const val CHANNEL_ID = "yang_music_playback_channel"
        const val NOTIFICATION_ID = 1001
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()

        // 1. Audio Attributes for Music playback & handle noisy (headphone disconnect)
        val audioAttributes = AudioAttributes.Builder()
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .setUsage(C.USAGE_MEDIA)
            .build()

        // 2. Build ExoPlayer using YangCrossfadeBus + YangRenderersFactory (shared PCM bus + Yin/Yang DSP)
        val bus = com.yang.player.audio.YangCrossfadeBus(this)
        val initialDeckSink = bus.createDeckSink(com.yang.player.audio.DeckRole.SOLO_DRIVER)
        val renderersFactory = YangRenderersFactory(this, initialDeckSink)
        val exoPlayer = ExoPlayer.Builder(this, renderersFactory)
            .setLoadControl(DefaultLoadControl.Builder()
                .setBufferDurationsMs(15_000, 50_000, 500, 1_500)
                .build())
            .setMediaSourceFactory(DefaultMediaSourceFactory(this).setDataSourceFactory(OnlinePlayback.factory(this)))
            .setAudioAttributes(audioAttributes, /* handleAudioFocus = */ false)
            .setHandleAudioBecomingNoisy(false)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        exoPlayer.trackSelectionParameters = TrackSelectionParameters.Builder(this)
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true).build()

        val audioEngine = AudioEngineStore.get(this)
        val analyticsListener = object : AnalyticsListener {
            override fun onAudioDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) { audioEngine.decoder(decoderName) }
            override fun onAudioInputFormatChanged(eventTime: AnalyticsListener.EventTime, format: Format, decoderReuseEvaluation: DecoderReuseEvaluation?) {
                audioEngine.source(format.sampleMimeType.orEmpty(), format.averageBitrate)
                val item = if (eventTime.windowIndex in 0 until eventTime.timeline.windowCount)
                    eventTime.timeline.getWindow(eventTime.windowIndex, androidx.media3.common.Timeline.Window()).mediaItem else null
                val source = android.os.Bundle(item?.mediaMetadata?.extras ?: android.os.Bundle())
                source.putString("sourceId", item?.mediaId.orEmpty())
                source.putString("sourceTitle", item?.mediaMetadata?.title?.toString().orEmpty())
                if (format.sampleRate > 0) source.putInt("sourceRate", format.sampleRate)
                val codec = when (format.sampleMimeType) {
                    "audio/flac" -> "FLAC"; "audio/mpeg" -> "MP3"; "audio/mp4a-latm" -> "AAC"
                    "audio/opus" -> "Opus"; "audio/vorbis" -> "Vorbis"; "audio/raw" -> "PCM"
                    else -> source.getString("sourceCodec", format.sampleMimeType.orEmpty())
                }
                source.putString("sourceCodec", codec)
                com.yang.player.audio.YinConnector.get(this@YangAudioService).updateSource(source)
            }
        }
        audioAnalyticsListener = analyticsListener
        exoPlayer.addAnalyticsListener(analyticsListener)

        val swappable = SwappableExoPlayer(exoPlayer)
        val crossfade = YangCrossfadeEngine(
            context = this,
            swappable = swappable,
            bus = bus,
            initialDeckSink = initialDeckSink,
            isDsdItem = { item -> forwardingPlayer?.isDsdItem(item) == true },
            onPlayerPromoted = { newActive, oldOutgoing ->
                oldOutgoing.removeAnalyticsListener(analyticsListener)
                newActive.addAnalyticsListener(analyticsListener)
                forwardingPlayer?.let { SleepTimerStore.attach(it, newActive) }
                player = newActive
            }
        )
        val dopPlayer = YangDopForwardingPlayer(this, swappable, bus, crossfade) { source ->
            val codec = source.getString("sourceCodec", "DSD")
            val dsdRate = source.getInt("sourceRate", 5644800)
            audioEngine.decoder("Yin DoP")
            audioEngine.source("audio/$codec", dsdRate * 2)
        }
        crossfadeBus = bus
        player = exoPlayer
        crossfadeEngine = crossfade
        forwardingPlayer = dopPlayer
        YinConnector.get(this).setMediaButtonHandler { key ->
            when (key) {
                KeyEvent.KEYCODE_MEDIA_PLAY -> dopPlayer.play()
                KeyEvent.KEYCODE_MEDIA_PAUSE -> dopPlayer.pause()
                KeyEvent.KEYCODE_MEDIA_STOP -> dopPlayer.stop()
                KeyEvent.KEYCODE_MEDIA_NEXT -> dopPlayer.seekToNextMediaItem()
                KeyEvent.KEYCODE_MEDIA_PREVIOUS -> dopPlayer.seekToPreviousMediaItem()
            }
        }
        checkpoint = PlaybackSessionStore(this)
        checkpoint.load()?.let { saved ->
            exoPlayer.setMediaItems(saved.songs.mapIndexed { index, song ->
                PlaybackSessionStore.item(song, index in saved.automaticIndices)
            }, saved.index, saved.positionMs)
            exoPlayer.repeatMode = saved.repeat.takeIf { it in Player.REPEAT_MODE_OFF..Player.REPEAT_MODE_ALL } ?: Player.REPEAT_MODE_OFF
            exoPlayer.shuffleModeEnabled = saved.shuffle
            exoPlayer.playWhenReady = false
        }
        listeningTracker = ServiceListeningTracker(this, dopPlayer)
        SleepTimerStore.attach(dopPlayer, exoPlayer)

        // 3. PendingIntent for opening MainActivity on notification click
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        // 4. Initialize MediaSession (intercepting DSD items for native Yin DoP)
        mediaSession = MediaSession.Builder(this, dopPlayer)
            .setSessionActivity(pendingIntent)
            .setCallback(MediaSessionCallback())
            .build()

        // 5. Save the playback checkpoint
        dopPlayer.addListener(object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (!playWhenReady && dopPlayer.currentMediaItem != null) {
                    Log.i("YangPlayback", "Paused: reason=$reason state=${dopPlayer.playbackState}")
                }
            }

            override fun onEvents(player: Player, events: Player.Events) {
                if (events.containsAny(Player.EVENT_TIMELINE_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_MEDIA_METADATA_CHANGED)) {
                    checkpoint.saveQueue(player)
                } else {
                    checkpoint.savePosition(player)
                }
            }

        })
        sessionArtwork = SessionArtworkPublisher(this, dopPlayer)
        checkpointHandler.postDelayed(savePosition, 3000)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
        return mediaSession
    }

    override fun onDestroy() {
        sessionArtwork?.close(); sessionArtwork = null
        YinConnector.get(this).setMediaButtonHandler(null)
        checkpointHandler.removeCallbacks(savePosition)
        listeningTracker?.close(); listeningTracker = null
        forwardingPlayer?.let { SleepTimerStore.detach(it); checkpoint.saveQueue(it) }
        mediaSession?.run {
            crossfadeEngine?.release()
            crossfadeEngine = null
            player.release()
            release()
            mediaSession = null
        }
        crossfadeEngine?.release()
        crossfadeEngine = null
        crossfadeBus?.release()
        crossfadeBus = null
        audioAnalyticsListener = null
        forwardingPlayer = null
        player = null
        super.onDestroy()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val name = getString(R.string.channel_name)
            val descriptionText = getString(R.string.channel_description)
            val importance = NotificationManager.IMPORTANCE_LOW
            val channel = NotificationChannel(CHANNEL_ID, name, importance).apply {
                description = descriptionText
                setShowBadge(false)
            }
            val notificationManager: NotificationManager =
                getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            notificationManager.createNotificationChannel(channel)
        }
    }

    private inner class MediaSessionCallback : MediaSession.Callback {
        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>
        ): com.google.common.util.concurrent.ListenableFuture<MutableList<MediaItem>> {
            // Keep the original MediaItems and URIs intact without overriding
            return com.google.common.util.concurrent.Futures.immediateFuture(mediaItems)
        }
    }
}

