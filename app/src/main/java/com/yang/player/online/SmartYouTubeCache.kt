package com.yang.player.online

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.media3.common.util.UnstableApi
import com.yang.player.data.ListeningHistoryStore
import com.yang.player.data.ListeningProfile
import com.yang.player.data.ListeningSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean

data class SmartCacheState(
    val enabled: Boolean = true,
    val wifiOnly: Boolean = true,
    val cachedSongs: Int = 0,
    val cachedBytes: Long = 0L,
    val syncing: Boolean = false,
    val status: String = ""
)

/**
 * Automatically caches the user's top-played and favorited YouTube tracks
 * inside Media3's `SimpleCache` on unmetered/Wi-Fi connections so they open
 * instantaneously and survive brief connection drops.
 */
@UnstableApi
object SmartYouTubeCache {
    private const val PREFS_NAME = "smart_yt_cache"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_WIFI_ONLY = "wifi_only"
    private const val DEFAULT_MAX_SONGS = 20

    private val _state = MutableStateFlow(SmartCacheState())
    val state = _state.asStateFlow()

    private val loaded = AtomicBoolean(false)
    private val syncingFlag = AtomicBoolean(false)

    private fun ensureLoaded(context: Context) {
        if (!loaded.compareAndSet(false, true)) return
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        _state.value = _state.value.copy(
            enabled = prefs.getBoolean(KEY_ENABLED, true),
            wifiOnly = prefs.getBoolean(KEY_WIFI_ONLY, true)
        )
    }

    internal fun selectCandidates(profile: ListeningProfile, maxSongs: Int = DEFAULT_MAX_SONGS): List<String> {
        if (maxSongs <= 0) return emptyList()
        return profile.tracks.entries
            .asSequence()
            .filter { (id, stats) ->
                stats.resolvedSource(id) == ListeningSource.YOUTUBE &&
                    stats.mediaUri.startsWith("yangyoutube://watch/")
            }
            .sortedByDescending { (id, stats) ->
                val favBonus = if (id in profile.favoriteIds) 100_000L else 0L
                val playScore = stats.playCount.toLong() * 1_000L
                val minutesScore = stats.listenedMs / 60_000L
                favBonus + playScore + minutesScore
            }
            .map { it.value.mediaUri }
            .distinct()
            .take(maxSongs)
            .toList()
    }

    fun refreshStats(context: Context) {
        val app = context.applicationContext
        ensureLoaded(app)
        Thread({
            val (count, bytes) = OnlinePlayback.cacheStats(app)
            _state.value = _state.value.copy(cachedSongs = count, cachedBytes = bytes)
        }, "YangSmartCacheStats").apply { isDaemon = true }.start()
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        val app = context.applicationContext
        ensureLoaded(app)
        app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_ENABLED, enabled).apply()
        _state.value = _state.value.copy(enabled = enabled, status = "")
        if (enabled) scheduleSync(app, delayMs = 600L, force = false)
    }

    fun setWifiOnly(context: Context, wifiOnly: Boolean) {
        val app = context.applicationContext
        ensureLoaded(app)
        app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_WIFI_ONLY, wifiOnly).apply()
        _state.value = _state.value.copy(wifiOnly = wifiOnly)
    }

    fun scheduleSync(context: Context, delayMs: Long = 8_000L, force: Boolean = false) {
        val app = context.applicationContext
        ensureLoaded(app)
        if (!force && !_state.value.enabled) return
        if (!syncingFlag.compareAndSet(false, true)) return

        Thread({
            try {
                if (delayMs > 0L) Thread.sleep(delayMs)
                val current = _state.value
                if (!force && !current.enabled) return@Thread
                if (current.wifiOnly && !force && !isUnmeteredOrWifi(app)) {
                    _state.value = _state.value.copy(syncing = false, status = "Esperando Wi-Fi")
                    return@Thread
                }

                val profile = ListeningHistoryStore.get(app).profile.value
                val candidates = selectCandidates(profile, DEFAULT_MAX_SONGS)
                val missing = candidates.filterNot { OnlinePlayback.isTrackCached(app, it) }
                if (missing.isEmpty()) {
                    val (count, bytes) = OnlinePlayback.cacheStats(app)
                    _state.value = _state.value.copy(
                        cachedSongs = count,
                        cachedBytes = bytes,
                        syncing = false,
                        status = if (candidates.isEmpty()) "Sin favoritas aún" else "Todo sincronizado"
                    )
                    return@Thread
                }

                _state.value = _state.value.copy(
                    syncing = true,
                    status = "Guardando 0/${missing.size}…"
                )
                var saved = 0
                for ((index, uri) in missing.withIndex()) {
                    if (!force && !_state.value.enabled) break
                    if (_state.value.wifiOnly && !force && !isUnmeteredOrWifi(app)) {
                        _state.value = _state.value.copy(status = "Pausado (sin Wi-Fi)")
                        break
                    }
                    _state.value = _state.value.copy(
                        syncing = true,
                        status = "Guardando ${index + 1}/${missing.size}…"
                    )
                    if (OnlinePlayback.cacheFullTrack(app, uri)) {
                        saved++
                    }
                }
                val (count, bytes) = OnlinePlayback.cacheStats(app)
                _state.value = _state.value.copy(
                    cachedSongs = count,
                    cachedBytes = bytes,
                    syncing = false,
                    status = if (saved > 0) "Listo (+$saved)" else "Al día"
                )
            } catch (_: InterruptedException) {
                // Ignored on shutdown.
            } catch (_: Throwable) {
                _state.value = _state.value.copy(syncing = false, status = "")
            } finally {
                syncingFlag.set(false)
            }
        }, "YangSmartCacheSync").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
            start()
        }
    }

    fun clear(context: Context) {
        val app = context.applicationContext
        ensureLoaded(app)
        Thread({
            OnlinePlayback.clearAudioCache(app)
            val (count, bytes) = OnlinePlayback.cacheStats(app)
            _state.value = _state.value.copy(
                cachedSongs = count,
                cachedBytes = bytes,
                syncing = false,
                status = "Caché vacía"
            )
        }, "YangSmartCacheClear").apply { isDaemon = true }.start()
    }

    private fun isUnmeteredOrWifi(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }
}
