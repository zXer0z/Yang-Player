package com.yang.player.player

import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import com.yang.player.audio.NextRoomStore
import com.yang.player.audio.PlaybackSpeedAudioSink
import com.yang.player.audio.PrimaryMixingAudioSink
import com.yang.player.audio.YangCrossfadeMixer
import com.yang.player.audio.YinAudioSink

/** Platform/Media3 decoders feed the app-owned native PCM engine. */
@UnstableApi
class YangRenderersFactory(
    context: Context,
    private val crossfadeMixer: YangCrossfadeMixer? = null
) : DefaultRenderersFactory(context) {

    init {
        setEnableDecoderFallback(true)
        setExtensionRendererMode(EXTENSION_RENDERER_MODE_ON)
    }

    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioTrackPlaybackParams: Boolean
    ): AudioSink {
        val outputSink: AudioSink = YinAudioSink(context).let { base ->
            if (crossfadeMixer != null) PrimaryMixingAudioSink(base, crossfadeMixer, NextRoomStore.get(context)) else base
        }
        return PlaybackSpeedAudioSink(outputSink)
    }
}
