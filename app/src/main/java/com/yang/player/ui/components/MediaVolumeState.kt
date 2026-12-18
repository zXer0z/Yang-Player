package com.yang.player.ui.components

import android.content.Context
import android.database.ContentObserver
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** The system music stream is authoritative, including headset and hardware-key changes. */
@Stable
internal class MediaVolumeState(context: Context) {
    private val manager = context.getSystemService(AudioManager::class.java)
    var fraction by mutableFloatStateOf(0f); private set
    fun refresh() {
        val max = manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        fraction = (manager.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / max).coerceIn(0f, 1f)
    }
    @JvmName("applyFraction")
    fun setFraction(value: Float) {
        val max = manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val level = (value.coerceIn(0f, 1f) * max).roundToInt()
        try {
            if (level != manager.getStreamVolume(AudioManager.STREAM_MUSIC)) {
                manager.setStreamVolume(AudioManager.STREAM_MUSIC, level, 0)
            }
        } catch (_: SecurityException) {
            // Keep Android's accepted value when the system restricts volume changes.
        } finally { refresh() }
    }
    init { refresh() }
}

@Composable
internal fun rememberMediaVolume(): MediaVolumeState {
    val context = LocalContext.current.applicationContext
    val owner = LocalLifecycleOwner.current
    val state = remember(context) { MediaVolumeState(context) }
    DisposableEffect(context, state) {
        val handler = Handler(Looper.getMainLooper())
        val observer = object : ContentObserver(handler) { override fun onChange(selfChange: Boolean) { state.refresh() } }
        val manager = context.getSystemService(AudioManager::class.java)
        val routes = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) { state.refresh() }
            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) { state.refresh() }
        }
        context.contentResolver.registerContentObserver(Settings.System.CONTENT_URI, true, observer)
        manager.registerAudioDeviceCallback(routes, handler)
        onDispose { context.contentResolver.unregisterContentObserver(observer); manager.unregisterAudioDeviceCallback(routes) }
    }
    LaunchedEffect(owner, state) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) { state.refresh(); delay(250) }
        }
    }
    return state
}
