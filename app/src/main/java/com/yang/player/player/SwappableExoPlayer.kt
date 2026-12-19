package com.yang.player.player

import android.os.Looper
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.TextureView
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.FlagSet
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Metadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Stable `Player` facade wrapping a swappable active `ExoPlayer` instance so `MediaSession`,
 * `YangDopForwardingPlayer`, listeners, and UI controllers stay seamlessly bound across
 * dual-player crossfade promotions.
 */
@UnstableApi
class SwappableExoPlayer(initial: ExoPlayer) : Player {
    @Volatile var current: ExoPlayer = initial
        private set

    private val listeners = CopyOnWriteArraySet<Player.Listener>()

    private val bridge = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (player !== current) return
            listeners.forEach { it.onEvents(this@SwappableExoPlayer, events) }
        }

        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            listeners.forEach { it.onTimelineChanged(timeline, reason) }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            listeners.forEach { it.onMediaItemTransition(mediaItem, reason) }
        }

        override fun onTracksChanged(tracks: Tracks) {
            listeners.forEach { it.onTracksChanged(tracks) }
        }

        override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
            listeners.forEach { it.onMediaMetadataChanged(mediaMetadata) }
        }

        override fun onPlaylistMetadataChanged(mediaMetadata: MediaMetadata) {
            listeners.forEach { it.onPlaylistMetadataChanged(mediaMetadata) }
        }

        override fun onIsLoadingChanged(isLoading: Boolean) {
            listeners.forEach { it.onIsLoadingChanged(isLoading) }
        }

        override fun onAvailableCommandsChanged(availableCommands: Player.Commands) {
            listeners.forEach { it.onAvailableCommandsChanged(availableCommands) }
        }

        override fun onTrackSelectionParametersChanged(parameters: TrackSelectionParameters) {
            listeners.forEach { it.onTrackSelectionParametersChanged(parameters) }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            listeners.forEach { it.onPlaybackStateChanged(playbackState) }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            listeners.forEach { it.onPlayWhenReadyChanged(playWhenReady, reason) }
        }

        override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
            listeners.forEach { it.onPlaybackSuppressionReasonChanged(playbackSuppressionReason) }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            listeners.forEach { it.onIsPlayingChanged(isPlaying) }
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            listeners.forEach { it.onRepeatModeChanged(repeatMode) }
        }

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            listeners.forEach { it.onShuffleModeEnabledChanged(shuffleModeEnabled) }
        }

        override fun onPlayerError(error: PlaybackException) {
            listeners.forEach { it.onPlayerError(error) }
        }

        override fun onPlayerErrorChanged(error: PlaybackException?) {
            listeners.forEach { it.onPlayerErrorChanged(error) }
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int
        ) {
            listeners.forEach { it.onPositionDiscontinuity(oldPosition, newPosition, reason) }
        }

        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
            listeners.forEach { it.onPlaybackParametersChanged(playbackParameters) }
        }

        override fun onSeekBackIncrementChanged(seekBackIncrementMs: Long) {
            listeners.forEach { it.onSeekBackIncrementChanged(seekBackIncrementMs) }
        }

        override fun onSeekForwardIncrementChanged(seekForwardIncrementMs: Long) {
            listeners.forEach { it.onSeekForwardIncrementChanged(seekForwardIncrementMs) }
        }

        override fun onMaxSeekToPreviousPositionChanged(maxSeekToPreviousPositionMs: Long) {
            listeners.forEach { it.onMaxSeekToPreviousPositionChanged(maxSeekToPreviousPositionMs) }
        }

        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            listeners.forEach { it.onAudioSessionIdChanged(audioSessionId) }
        }

        override fun onAudioAttributesChanged(audioAttributes: AudioAttributes) {
            listeners.forEach { it.onAudioAttributesChanged(audioAttributes) }
        }

        override fun onVolumeChanged(volume: Float) {
            listeners.forEach { it.onVolumeChanged(volume) }
        }

        override fun onSkipSilenceEnabledChanged(skipSilenceEnabled: Boolean) {
            listeners.forEach { it.onSkipSilenceEnabledChanged(skipSilenceEnabled) }
        }

        override fun onDeviceInfoChanged(deviceInfo: DeviceInfo) {
            listeners.forEach { it.onDeviceInfoChanged(deviceInfo) }
        }

        override fun onDeviceVolumeChanged(volume: Int, muted: Boolean) {
            listeners.forEach { it.onDeviceVolumeChanged(volume, muted) }
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            listeners.forEach { it.onVideoSizeChanged(videoSize) }
        }

        override fun onSurfaceSizeChanged(width: Int, height: Int) {
            listeners.forEach { it.onSurfaceSizeChanged(width, height) }
        }

        override fun onRenderedFirstFrame() {
            listeners.forEach { it.onRenderedFirstFrame() }
        }

        override fun onCues(cueGroup: CueGroup) {
            listeners.forEach { it.onCues(cueGroup) }
        }

        override fun onMetadata(metadata: Metadata) {
            listeners.forEach { it.onMetadata(metadata) }
        }
    }

    init {
        initial.addListener(bridge)
    }

    /** Atomically switches the active backing `ExoPlayer` and emits transition events to all listeners. */
    fun swap(newPlayer: ExoPlayer, transitionReason: Int): ExoPlayer {
        val oldPlayer = current
        if (oldPlayer === newPlayer) return oldPlayer

        val oldIdx = oldPlayer.currentMediaItemIndex.coerceAtLeast(0)
        val oldItem = oldPlayer.currentMediaItem
        val oldPos = oldPlayer.currentPosition.coerceAtLeast(0L)
        val oldInfo = Player.PositionInfo(null, oldIdx, oldItem, null, oldIdx, oldPos, oldPos, C.INDEX_UNSET, C.INDEX_UNSET)

        oldPlayer.removeListener(bridge)
        current = newPlayer
        newPlayer.addListener(bridge)

        val newIdx = newPlayer.currentMediaItemIndex.coerceAtLeast(0)
        val newItem = newPlayer.currentMediaItem
        val newPos = newPlayer.currentPosition.coerceAtLeast(0L)
        val newInfo = Player.PositionInfo(null, newIdx, newItem, null, newIdx, newPos, newPos, C.INDEX_UNSET, C.INDEX_UNSET)
        val discReason = if (transitionReason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK) {
            Player.DISCONTINUITY_REASON_SEEK
        } else {
            Player.DISCONTINUITY_REASON_AUTO_TRANSITION
        }
        val timeline = newPlayer.currentTimeline
        val metadata = newPlayer.mediaMetadata
        val state = newPlayer.playbackState
        val playWhenReady = newPlayer.playWhenReady
        val isPlaying = newPlayer.isPlaying
        val isLoading = newPlayer.isLoading
        val tracks = newPlayer.currentTracks

        val events = Player.Events(
            FlagSet.Builder().addAll(
                Player.EVENT_TIMELINE_CHANGED,
                Player.EVENT_MEDIA_ITEM_TRANSITION,
                Player.EVENT_MEDIA_METADATA_CHANGED,
                Player.EVENT_PLAYBACK_STATE_CHANGED,
                Player.EVENT_PLAY_WHEN_READY_CHANGED,
                Player.EVENT_IS_PLAYING_CHANGED,
                Player.EVENT_IS_LOADING_CHANGED,
                Player.EVENT_POSITION_DISCONTINUITY,
                Player.EVENT_TRACKS_CHANGED,
                Player.EVENT_PLAYER_ERROR
            ).build()
        )

        listeners.forEach { listener ->
            listener.onTimelineChanged(timeline, Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED)
            listener.onPositionDiscontinuity(oldInfo, newInfo, discReason)
            listener.onMediaItemTransition(newItem, transitionReason)
            listener.onMediaMetadataChanged(metadata)
            listener.onTracksChanged(tracks)
            listener.onIsLoadingChanged(isLoading)
            listener.onPlaybackStateChanged(state)
            listener.onPlayWhenReadyChanged(playWhenReady, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            listener.onIsPlayingChanged(isPlaying)
            listener.onEvents(this, events)
        }
        return oldPlayer
    }

    override fun getApplicationLooper(): Looper = current.applicationLooper
    override fun addListener(listener: Player.Listener) { listeners.add(listener) }
    override fun removeListener(listener: Player.Listener) { listeners.remove(listener) }

    override fun setMediaItems(mediaItems: MutableList<MediaItem>) = current.setMediaItems(mediaItems)
    override fun setMediaItems(mediaItems: MutableList<MediaItem>, resetPosition: Boolean) = current.setMediaItems(mediaItems, resetPosition)
    override fun setMediaItems(mediaItems: MutableList<MediaItem>, startIndex: Int, startPositionMs: Long) = current.setMediaItems(mediaItems, startIndex, startPositionMs)
    override fun setMediaItem(mediaItem: MediaItem) = current.setMediaItem(mediaItem)
    override fun setMediaItem(mediaItem: MediaItem, startPositionMs: Long) = current.setMediaItem(mediaItem, startPositionMs)
    override fun setMediaItem(mediaItem: MediaItem, resetPosition: Boolean) = current.setMediaItem(mediaItem, resetPosition)
    override fun addMediaItem(mediaItem: MediaItem) = current.addMediaItem(mediaItem)
    override fun addMediaItem(index: Int, mediaItem: MediaItem) = current.addMediaItem(index, mediaItem)
    override fun addMediaItems(mediaItems: MutableList<MediaItem>) = current.addMediaItems(mediaItems)
    override fun addMediaItems(index: Int, mediaItems: MutableList<MediaItem>) = current.addMediaItems(index, mediaItems)
    override fun moveMediaItem(currentIndex: Int, newIndex: Int) = current.moveMediaItem(currentIndex, newIndex)
    override fun moveMediaItems(fromIndex: Int, toIndex: Int, newIndex: Int) = current.moveMediaItems(fromIndex, toIndex, newIndex)
    override fun replaceMediaItem(index: Int, mediaItem: MediaItem) = current.replaceMediaItem(index, mediaItem)
    override fun replaceMediaItems(fromIndex: Int, toIndex: Int, mediaItems: MutableList<MediaItem>) = current.replaceMediaItems(fromIndex, toIndex, mediaItems)
    override fun removeMediaItem(index: Int) = current.removeMediaItem(index)
    override fun removeMediaItems(fromIndex: Int, toIndex: Int) = current.removeMediaItems(fromIndex, toIndex)
    override fun clearMediaItems() = current.clearMediaItems()

    override fun isCommandAvailable(command: Int): Boolean = current.isCommandAvailable(command)
    override fun canAdvertiseSession(): Boolean = current.canAdvertiseSession()
    override fun getAvailableCommands(): Player.Commands = current.availableCommands
    override fun prepare() = current.prepare()
    override fun getPlaybackState(): Int = current.playbackState
    override fun getPlaybackSuppressionReason(): Int = current.playbackSuppressionReason
    override fun isPlaying(): Boolean = current.isPlaying
    override fun getPlayerError(): PlaybackException? = current.playerError
    override fun play() = current.play()
    override fun pause() = current.pause()
    override fun setPlayWhenReady(playWhenReady: Boolean) { current.playWhenReady = playWhenReady }
    override fun getPlayWhenReady(): Boolean = current.playWhenReady
    override fun setRepeatMode(repeatMode: Int) { current.repeatMode = repeatMode }
    override fun getRepeatMode(): Int = current.repeatMode
    override fun setShuffleModeEnabled(shuffleModeEnabled: Boolean) { current.shuffleModeEnabled = shuffleModeEnabled }
    override fun getShuffleModeEnabled(): Boolean = current.shuffleModeEnabled
    override fun isLoading(): Boolean = current.isLoading

    override fun seekToDefaultPosition() = current.seekToDefaultPosition()
    override fun seekToDefaultPosition(mediaItemIndex: Int) = current.seekToDefaultPosition(mediaItemIndex)
    override fun seekTo(positionMs: Long) = current.seekTo(positionMs)
    override fun seekTo(mediaItemIndex: Int, positionMs: Long) = current.seekTo(mediaItemIndex, positionMs)
    override fun getSeekBackIncrement(): Long = current.seekBackIncrement
    override fun seekBack() = current.seekBack()
    override fun getSeekForwardIncrement(): Long = current.seekForwardIncrement
    override fun seekForward() = current.seekForward()

    override fun hasPreviousMediaItem(): Boolean = current.hasPreviousMediaItem()
    @Deprecated("Deprecated in Media3") override fun seekToPreviousWindow() = current.seekToPreviousWindow()
    override fun seekToPreviousMediaItem() = current.seekToPreviousMediaItem()
    override fun getMaxSeekToPreviousPosition(): Long = current.maxSeekToPreviousPosition
    override fun seekToPrevious() = current.seekToPrevious()

    @Deprecated("Deprecated in Media3") override fun hasNext(): Boolean = current.hasNext()
    @Deprecated("Deprecated in Media3") override fun hasNextWindow(): Boolean = current.hasNextWindow()
    override fun hasNextMediaItem(): Boolean = current.hasNextMediaItem()
    @Deprecated("Deprecated in Media3") override fun next() = current.next()
    @Deprecated("Deprecated in Media3") override fun seekToNextWindow() = current.seekToNextWindow()
    override fun seekToNextMediaItem() = current.seekToNextMediaItem()
    override fun seekToNext() = current.seekToNext()

    override fun setPlaybackParameters(playbackParameters: PlaybackParameters) { current.playbackParameters = playbackParameters }
    override fun setPlaybackSpeed(speed: Float) = current.setPlaybackSpeed(speed)
    override fun getPlaybackParameters(): PlaybackParameters = current.playbackParameters
    override fun stop() = current.stop()
    override fun release() {
        current.removeListener(bridge)
        listeners.clear()
        current.release()
    }

    override fun getCurrentTracks(): Tracks = current.currentTracks
    override fun getTrackSelectionParameters(): TrackSelectionParameters = current.trackSelectionParameters
    override fun setTrackSelectionParameters(parameters: TrackSelectionParameters) { current.trackSelectionParameters = parameters }
    override fun getMediaMetadata(): MediaMetadata = current.mediaMetadata
    override fun getPlaylistMetadata(): MediaMetadata = current.playlistMetadata
    override fun setPlaylistMetadata(mediaMetadata: MediaMetadata) { current.playlistMetadata = mediaMetadata }
    override fun getCurrentManifest(): Any? = current.currentManifest
    override fun getCurrentTimeline(): Timeline = current.currentTimeline
    override fun getCurrentPeriodIndex(): Int = current.currentPeriodIndex
    @Deprecated("Deprecated in Media3") override fun getCurrentWindowIndex(): Int = current.currentWindowIndex
    override fun getCurrentMediaItemIndex(): Int = current.currentMediaItemIndex
    @Deprecated("Deprecated in Media3") override fun getNextWindowIndex(): Int = current.nextWindowIndex
    override fun getNextMediaItemIndex(): Int = current.nextMediaItemIndex
    @Deprecated("Deprecated in Media3") override fun getPreviousWindowIndex(): Int = current.previousWindowIndex
    override fun getPreviousMediaItemIndex(): Int = current.previousMediaItemIndex
    override fun getCurrentMediaItem(): MediaItem? = current.currentMediaItem
    override fun getMediaItemCount(): Int = current.mediaItemCount
    override fun getMediaItemAt(index: Int): MediaItem = current.getMediaItemAt(index)

    override fun getDuration(): Long = current.duration
    override fun getCurrentPosition(): Long = current.currentPosition
    override fun getBufferedPosition(): Long = current.bufferedPosition
    override fun getBufferedPercentage(): Int = current.bufferedPercentage
    override fun getTotalBufferedDuration(): Long = current.totalBufferedDuration
    @Deprecated("Deprecated in Media3") override fun isCurrentWindowDynamic(): Boolean = current.isCurrentWindowDynamic
    override fun isCurrentMediaItemDynamic(): Boolean = current.isCurrentMediaItemDynamic
    @Deprecated("Deprecated in Media3") override fun isCurrentWindowLive(): Boolean = current.isCurrentWindowLive
    override fun isCurrentMediaItemLive(): Boolean = current.isCurrentMediaItemLive
    override fun getCurrentLiveOffset(): Long = current.currentLiveOffset
    @Deprecated("Deprecated in Media3") override fun isCurrentWindowSeekable(): Boolean = current.isCurrentWindowSeekable
    override fun isCurrentMediaItemSeekable(): Boolean = current.isCurrentMediaItemSeekable
    override fun isPlayingAd(): Boolean = current.isPlayingAd
    override fun getCurrentAdGroupIndex(): Int = current.currentAdGroupIndex
    override fun getCurrentAdIndexInAdGroup(): Int = current.currentAdIndexInAdGroup
    override fun getContentDuration(): Long = current.contentDuration
    override fun getContentPosition(): Long = current.contentPosition
    override fun getContentBufferedPosition(): Long = current.contentBufferedPosition

    override fun getAudioAttributes(): AudioAttributes = current.audioAttributes
    override fun setAudioAttributes(audioAttributes: AudioAttributes, handleAudioFocus: Boolean) = current.setAudioAttributes(audioAttributes, handleAudioFocus)
    override fun setVolume(volume: Float) { current.volume = volume }
    override fun getVolume(): Float = current.volume

    override fun clearVideoSurface() = current.clearVideoSurface()
    override fun clearVideoSurface(surface: Surface?) = current.clearVideoSurface(surface)
    override fun setVideoSurface(surface: Surface?) = current.setVideoSurface(surface)
    override fun setVideoSurfaceHolder(surfaceHolder: SurfaceHolder?) = current.setVideoSurfaceHolder(surfaceHolder)
    override fun clearVideoSurfaceHolder(surfaceHolder: SurfaceHolder?) = current.clearVideoSurfaceHolder(surfaceHolder)
    override fun setVideoSurfaceView(surfaceView: SurfaceView?) = current.setVideoSurfaceView(surfaceView)
    override fun clearVideoSurfaceView(surfaceView: SurfaceView?) = current.clearVideoSurfaceView(surfaceView)
    override fun setVideoTextureView(textureView: TextureView?) = current.setVideoTextureView(textureView)
    override fun clearVideoTextureView(textureView: TextureView?) = current.clearVideoTextureView(textureView)
    override fun getVideoSize(): VideoSize = current.videoSize
    override fun getSurfaceSize(): Size = current.surfaceSize
    override fun getCurrentCues(): CueGroup = current.currentCues

    override fun getDeviceInfo(): DeviceInfo = current.deviceInfo
    override fun getDeviceVolume(): Int = current.deviceVolume
    override fun isDeviceMuted(): Boolean = current.isDeviceMuted
    @Deprecated("Deprecated in Media3") override fun setDeviceVolume(deviceVolume: Int) = current.setDeviceVolume(deviceVolume)
    override fun setDeviceVolume(deviceVolume: Int, flags: Int) = current.setDeviceVolume(deviceVolume, flags)
    @Deprecated("Deprecated in Media3") override fun increaseDeviceVolume() = current.increaseDeviceVolume()
    override fun increaseDeviceVolume(flags: Int) = current.increaseDeviceVolume(flags)
    @Deprecated("Deprecated in Media3") override fun decreaseDeviceVolume() = current.decreaseDeviceVolume()
    override fun decreaseDeviceVolume(flags: Int) = current.decreaseDeviceVolume(flags)
    @Deprecated("Deprecated in Media3") override fun setDeviceMuted(muted: Boolean) = current.setDeviceMuted(muted)
    override fun setDeviceMuted(muted: Boolean, flags: Int) = current.setDeviceMuted(muted, flags)
}
