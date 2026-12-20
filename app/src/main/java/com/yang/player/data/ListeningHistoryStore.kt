package com.yang.player.data

import android.content.Context
import com.yang.player.model.Song
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.Locale

/** Private on-device history with per-track metadata snapshots and source tags. */
class ListeningHistoryStore private constructor(context: Context) {
    private val preferences = context.getSharedPreferences("listening_history_v1", Context.MODE_PRIVATE)
    private val state = MutableStateFlow(load())
    val profile = state.asStateFlow()

    private fun load(): ListeningProfile {
        val tracks = mutableMapOf<String, TrackListeningStats>()
        runCatching {
            val json = JSONObject(preferences.getString("tracks", "{}") ?: "{}")
            json.keys().forEach { id ->
                val item = json.optJSONObject(id) ?: return@forEach
                tracks[id] = TrackListeningStats(
                    playCount = item.optInt("plays").coerceAtLeast(0),
                    listenedMs = item.optLong("listened").coerceAtLeast(0),
                    lastPlayedAt = item.optLong("last").coerceAtLeast(0),
                    resumePositionMs = item.optLong("position").coerceAtLeast(0),
                    title = item.optString("title", ""),
                    artist = item.optString("artist", ""),
                    album = item.optString("album", ""),
                    durationMs = item.optLong("duration").coerceAtLeast(0),
                    mediaUri = item.optString("uri", ""),
                    artworkUri = item.optString("art", ""),
                    source = item.optString("source", "")
                )
            }
        }
        val hourly = MutableList(24) { 0L }
        val monthly = mutableMapOf<String, Long>()
        runCatching {
            val arr = JSONArray(preferences.getString("hourly_ms", "[]") ?: "[]")
            for (i in 0 until minOf(24, arr.length())) {
                hourly[i] = arr.optLong(i).coerceAtLeast(0L)
            }
        }
        runCatching {
            val obj = JSONObject(preferences.getString("monthly_ms", "{}") ?: "{}")
            obj.keys().forEach { month ->
                monthly[month] = obj.optLong(month).coerceAtLeast(0L)
            }
        }
        return ListeningProfile(
            tracks = tracks,
            favoriteIds = preferences.getStringSet("favorites", emptySet()).orEmpty().toSet(),
            hourlyMs = hourly,
            monthlyMs = monthly
        )
    }

    @Synchronized
    fun record(
        songId: String,
        listenedMs: Long,
        positionMs: Long,
        qualifiedPlay: Boolean,
        title: String = "",
        artist: String = "",
        album: String = "",
        durationMs: Long = 0L,
        mediaUri: String = "",
        artworkUri: String = "",
        source: String = ""
    ) {
        val profile = state.value
        val previous = profile.tracks[songId] ?: TrackListeningStats()
        val updated = previous.copy(
            playCount = previous.playCount + if (qualifiedPlay) 1 else 0,
            listenedMs = previous.listenedMs + listenedMs.coerceAtLeast(0),
            lastPlayedAt = if (listenedMs > 0) System.currentTimeMillis() else previous.lastPlayedAt,
            resumePositionMs = positionMs.coerceAtLeast(0),
            title = title.ifBlank { previous.title },
            artist = artist.ifBlank { previous.artist },
            album = album.ifBlank { previous.album },
            durationMs = if (durationMs > 0L) durationMs else previous.durationMs,
            mediaUri = mediaUri.ifBlank { previous.mediaUri },
            artworkUri = artworkUri.ifBlank { previous.artworkUri },
            source = source.ifBlank { previous.source }
        )
        if (previous == updated) return
        persistTracks(profile, songId, updated, addBucketMs = listenedMs.coerceAtLeast(0L))
    }

    /** Saves display metadata for a track (e.g. an unplayed favorite) without altering listening stats. */
    @Synchronized
    fun recordMetadata(song: Song) {
        val profile = state.value
        val previous = profile.tracks[song.id] ?: TrackListeningStats()
        val src = when {
            song.isOnline -> ListeningSource.YOUTUBE.name
            song.mediaUri.startsWith(ServerLibrary.SCHEME) -> ListeningSource.NAVIDROME.name
            else -> ListeningSource.LOCAL.name
        }
        val updated = previous.copy(
            title = song.title.ifBlank { previous.title },
            artist = song.artist.ifBlank { previous.artist },
            album = song.album.ifBlank { previous.album },
            durationMs = if (song.durationMs > 0L) song.durationMs else previous.durationMs,
            mediaUri = song.mediaUri.ifBlank { previous.mediaUri },
            artworkUri = song.artworkUri.orEmpty().ifBlank { previous.artworkUri },
            source = src
        )
        if (previous == updated) return
        persistTracks(profile, song.id, updated)
    }

    private fun persistTracks(
        profile: ListeningProfile,
        songId: String,
        updated: TrackListeningStats,
        addBucketMs: Long = 0L
    ) {
        val favs = profile.favoriteIds
        val merged = profile.tracks + (songId to updated)
        val tracks = merged.entries
            .sortedWith(
                compareByDescending<Map.Entry<String, TrackListeningStats>> { it.key in favs }
                    .thenByDescending { it.value.lastPlayedAt }
            )
            .take(1500)
            .associate { it.toPair() }
        val json = JSONObject()
        tracks.forEach { (id, stats) ->
            val obj = JSONObject()
                .put("plays", stats.playCount)
                .put("listened", stats.listenedMs)
                .put("last", stats.lastPlayedAt)
                .put("position", stats.resumePositionMs)
            if (stats.title.isNotBlank()) obj.put("title", stats.title)
            if (stats.artist.isNotBlank()) obj.put("artist", stats.artist)
            if (stats.album.isNotBlank()) obj.put("album", stats.album)
            if (stats.durationMs > 0L) obj.put("duration", stats.durationMs)
            if (stats.mediaUri.isNotBlank()) obj.put("uri", stats.mediaUri)
            if (stats.artworkUri.isNotBlank()) obj.put("art", stats.artworkUri)
            if (stats.source.isNotBlank()) obj.put("source", stats.source)
            json.put(id, obj)
        }
        val editor = preferences.edit().putString("tracks", json.toString())
        var nextHourly = profile.hourlyMs
        var nextMonthly = profile.monthlyMs
        if (addBucketMs > 0L) {
            val cal = Calendar.getInstance()
            val hour = cal.get(Calendar.HOUR_OF_DAY).coerceIn(0, 23)
            val monthKey = String.format(Locale.US, "%04d-%02d", cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1)
            nextHourly = profile.hourlyMs.toMutableList().apply {
                while (size < 24) add(0L)
                this[hour] = this[hour] + addBucketMs
            }
            nextMonthly = profile.monthlyMs.toMutableMap().apply {
                this[monthKey] = (this[monthKey] ?: 0L) + addBucketMs
            }
            editor.putString("hourly_ms", JSONArray(nextHourly).toString())
            val monthlyJson = JSONObject()
            nextMonthly.forEach { (k, v) -> monthlyJson.put(k, v) }
            editor.putString("monthly_ms", monthlyJson.toString())
        }
        editor.apply()
        state.value = profile.copy(tracks = tracks, hourlyMs = nextHourly, monthlyMs = nextMonthly)
    }

    @Synchronized
    fun toggleFavorite(songId: String) {
        val profile = state.value
        val ids = profile.favoriteIds.toMutableSet()
        if (!ids.remove(songId)) ids.add(songId)
        preferences.edit().putStringSet("favorites", ids).apply()
        state.value = profile.copy(favoriteIds = ids)
    }

    companion object {
        @Volatile private var instance: ListeningHistoryStore? = null
        fun get(context: Context): ListeningHistoryStore = instance ?: synchronized(this) {
            instance ?: ListeningHistoryStore(context.applicationContext).also { instance = it }
        }
    }
}
