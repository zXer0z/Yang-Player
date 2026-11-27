package com.yang.player.player

import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import com.yang.player.audio.YinAudioSink
import com.yang.player.audio.PlaybackSpeedAudioSink

/** Platform/Media3 decoders feed the app-owned native PCM engine. */
@UnstableApi
class YangRenderersFactory(context: Context) : DefaultRenderersFactory(context) {

    init {
        setEnableDecoderFallback(true)
        setExtensionRendererMode(EXTENSION_RENDERER_MODE_ON)
    }

    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioTrackPlaybackParams: Boolean
    ): AudioSink {
        return PlaybackSpeedAudioSink(YinAudioSink(context))
    }
}

