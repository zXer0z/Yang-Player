package com.yang.player.online

import android.app.Activity
import android.content.Context
import android.net.Uri
import com.yang.player.model.AudioFormat
import com.yang.player.model.Song
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.extractor.Page
import java.io.File
import java.security.MessageDigest
import java.util.Locale

data class AccountInfo(val name: String = "Usuario", val handle: String = "", val avatar: String? = null, val connected: Boolean = false)
data class OnlinePlaylist(val id: String, val title: String, val subtitle: String, val image: String?, val publicUrl: String? = null)
data class OnlineShelf(val title: String, val songs: List<Song>, val playlists: List<OnlinePlaylist>)
internal enum class YouTubeDiscovery(val label: String, val query: String) {
    VIDEOS("Videos", "videos populares entretenimiento Perú"),
    MUSIC("Música", "videoclips oficiales música latina")
}
data class OnlineState(
    val query: String = "", val suggestions: List<String> = emptyList(), val recentQueries: List<String> = emptyList(),
    val results: List<Song> = emptyList(),
    val searchType: YouTubeSearchType = YouTubeSearchType.SONGS,
    val resultChannels: List<YouTubeChannel> = emptyList(), val resultPlaylists: List<OnlinePlaylist> = emptyList(),
    val shelves: List<OnlineShelf> = emptyList(), val playlists: List<OnlinePlaylist> = emptyList(),
    val searching: Boolean = false, val loadingHome: Boolean = false,
    val homeError: String? = null, val searchError: String? = null, val accountError: String? = null,
    val activePlaylist: OnlinePlaylist? = null,
    val loadingMore: Boolean = false, val hasMoreResults: Boolean = false, val moreError: String? = null,
    val correctedQuery: String = "", val resultTitle: String = "", val showingResults: Boolean = false,
    val cacheAvailable: Boolean = false
)

internal data class YouTubePreferences(
    val watchLater: List<Song> = emptyList(),
    val following: List<YouTubeChannel> = emptyList(),
    val hiddenTracks: Set<String> = emptySet(),
    val quietChannels: Set<String> = emptySet(),
    val autoplay: Boolean = true
) {
    fun allows(song: Song): Boolean = song.id !in hiddenTracks && song.artist.trim().lowercase(Locale.ROOT) !in quietChannels
}

/** Adapts the account implementation from MP3_player to the Compose/Media3 app. */
class OnlineCoordinator(context: Context, private val scope: CoroutineScope) {
    private val context = context.applicationContext
    private val profilePreferences = context.getSharedPreferences("youtube_profile", Context.MODE_PRIVATE)
    private val historyPreferences = context.getSharedPreferences("online_searches", Context.MODE_PRIVATE)
    private val memo = CatalogMemo(context)
    private val _knownTracks = MutableStateFlow(runCatching { JSONArray(historyPreferences.getString("saved_tracks", "[]")).songs() }.getOrDefault(emptyList()))
    val knownTracks = _knownTracks.asStateFlow()
    private val _account = MutableStateFlow(cachedAccount())
    val account = _account.asStateFlow()
    private val _accountBusy = MutableStateFlow(false)
    val accountBusy = _accountBusy.asStateFlow()
    private val _state = MutableStateFlow(OnlineState(recentQueries = recentQueries(OnlineHomeCache.scope(context))))
    val state = _state.asStateFlow()
    private var homeJob: Job? = null
    private var searchJob: Job? = null
    private var suggestionJob: Job? = null
    private var accountJob: Job? = null
    private var searchGeneration = 0L
    private var homeGeneration = 0L
    private var homeHistorySnapshot: List<YouTubeHistoryItem>? = null
    private var homeFeatured: Song? = null
    private var activeDiscoveryQuery: String? = null
    private var refreshHomeDiscovery = false
    private val homeRecommendations = java.util.concurrent.ConcurrentHashMap<String, List<Song>>()

    internal fun homeHistory(history: List<YouTubeHistoryItem>): List<YouTubeHistoryItem> {
        val current = homeHistorySnapshot
        if (current.isNullOrEmpty() && history.isNotEmpty()) {
            return history.toList().also { homeHistorySnapshot = it }
        }
        return current ?: history.toList().also { homeHistorySnapshot = it }
    }

    internal fun resetHomeFeed() {
        homeHistorySnapshot = null
        homeFeatured = null
        activeDiscoveryQuery = null
        homeRecommendations.clear()
        refreshHomeDiscovery = true
    }

    internal fun featuredHomeSong(candidates: List<Song>, recentIds: Set<String> = emptySet()): Song? {
        val existing = homeFeatured
        if (existing != null && candidates.any { it.id == existing.id }) return existing
        val lastId = personalPreferences.getString(KEY_LAST_FEATURED, null)
        val picked = selectFeaturedSong(candidates, recentIds, lastId) ?: return null
        homeFeatured = picked
        personalPreferences.edit().putString(KEY_LAST_FEATURED, picked.id).apply()
        return picked
    }

    internal suspend fun homeDiscovery(): List<Song> {
        val key = "${OnlineHomeCache.scope(context)}:discovery"
        homeRecommendations[key]?.let { return it }
        val query = activeDiscoveryQuery ?: run {
            val prev = personalPreferences.getString(KEY_LAST_DISCOVERY_QUERY, null)
            val pool = DISCOVERY_QUERIES.filter { it != prev }.ifEmpty { DISCOVERY_QUERIES }
            pool.random().also {
                activeDiscoveryQuery = it
                personalPreferences.edit().putString(KEY_LAST_DISCOVERY_QUERY, it).apply()
            }
        }
        val tracks = discoverQuery("discovery_q:$query", query, refreshHomeDiscovery).shuffled()
        refreshHomeDiscovery = false
        homeRecommendations[key] = tracks
        return tracks
    }

    internal suspend fun homeMusicPicks(history: List<YouTubeHistoryItem>): List<Song> {
        val seeds = selectMusicSeeds(history)
        if (seeds.isEmpty()) return emptyList()
        val key = "${OnlineHomeCache.scope(context)}:musicPicks:${seeds.joinToString(",") { it.id }}"
        homeRecommendations[key]?.let { return it }
        val playedIds = history.mapTo(mutableSetOf()) { it.song.id }
        val perSeed = coroutineScope {
            seeds.map { seed ->
                async(Dispatchers.IO) {
                    try {
                        recommendSearchQueue(seed, excludedIds = playedIds)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        emptyList()
                    }
                }
            }.awaitAll()
        }
        val merged = interleaveDistinct(perSeed)
        val unheard = merged.filter { it.id !in playedIds }
        val ordered = (unheard + merged.filter { it.id in playedIds }).distinctBy(Song::id)
        if (ordered.isNotEmpty()) {
            homeRecommendations[key] = ordered
        }
        return ordered
    }

    internal suspend fun homePicks(seed: Song, music: Boolean): List<Song> {
        val key = "${OnlineHomeCache.scope(context)}:${seed.id}:$music"
        return homeRecommendations[key] ?: (if (music) recommendSearchQueue(seed) else relatedVideos(seed))
            .also { homeRecommendations[key] = it }
    }
    private var nextSearchPage: Page? = null
    private var activeSearchType = YouTubeSearchType.SONGS
    private val personalPreferences = context.getSharedPreferences("youtube_experience", Context.MODE_PRIVATE)
    private val _preferences = MutableStateFlow(readPreferences())
    internal val preferences = _preferences.asStateFlow()
    private val _channel = MutableStateFlow<YouTubeChannelPage?>(null)
    internal val channel = _channel.asStateFlow()
    private var channelJob: Job? = null
    private var reopenChannel: (() -> Unit)? = null
    private var channelContent: YouTubeCatalog.ChannelContent? = null
    private var nextChannelVideos: Page? = null
    private var nextChannelPlaylists: Page? = null

    private fun readPreferences(): YouTubePreferences = runCatching {
        val json = JSONObject(personalPreferences.getString("data", "{}") ?: "{}")
        val channels = json.optJSONArray("following") ?: JSONArray()
        YouTubePreferences(
            watchLater = json.optJSONArray("later")?.songs().orEmpty(),
            following = (0 until channels.length()).mapNotNull { index -> channels.optJSONObject(index)?.let {
                val url = it.optString("url")
                if (url.isBlank()) null else YouTubeChannel(url, it.optString("name"), it.optString("image").ifBlank { null })
            } },
            hiddenTracks = json.optJSONArray("hidden")?.strings().orEmpty().toSet(),
            quietChannels = json.optJSONArray("quiet")?.strings().orEmpty().toSet(),
            autoplay = json.optBoolean("autoplay", true)
        )
    }.getOrDefault(YouTubePreferences())

    private fun editPreferences(edit: (YouTubePreferences) -> YouTubePreferences) {
        val value = edit(_preferences.value)
        _preferences.value = value
        val channels = JSONArray()
        value.following.forEach { channels.put(JSONObject().put("url", it.url).put("name", it.name).put("image", it.image)) }
        val json = JSONObject().put("later", songsJson(value.watchLater)).put("following", channels)
            .put("hidden", JSONArray(value.hiddenTracks)).put("quiet", JSONArray(value.quietChannels)).put("autoplay", value.autoplay)
        personalPreferences.edit().putString("data", json.toString()).apply()
    }

    internal fun toggleWatchLater(song: Song) = editPreferences { current ->
        val existing = current.watchLater.filterNot { it.id == song.id }
        current.copy(watchLater = if (existing.size == current.watchLater.size) listOf(song) + existing else existing)
    }

    internal fun toggleFollowing(channel: YouTubeChannel) = editPreferences { current ->
        val existing = current.following.filterNot { it.url == channel.url }
        current.copy(following = if (existing.size == current.following.size) existing + channel else existing)
    }

    internal fun hideRecommendation(song: Song) = editPreferences { it.copy(hiddenTracks = it.hiddenTracks + song.id) }
    internal fun quietChannel(song: Song) = editPreferences { it.copy(quietChannels = it.quietChannels + song.artist.trim().lowercase(Locale.ROOT)) }
    internal fun setAutoplay(enabled: Boolean) = editPreferences { it.copy(autoplay = enabled) }

    internal fun openChannel(channel: YouTubeChannel) = openChannel(channel) { channel }

    internal fun openChannel(song: Song) = openChannel(YouTubeChannel("", song.artist)) { YouTubeCatalog.uploader(song) }

    private fun openChannel(preview: YouTubeChannel, resolve: () -> YouTubeChannel) {
        channelJob?.cancel()
        reopenChannel = { openChannel(preview, resolve) }
        channelContent = null
        nextChannelVideos = null
        nextChannelPlaylists = null
        _channel.value = YouTubeChannelPage(preview)
        channelJob = scope.launch {
            try {
                val (content, videos, playlists) = withContext(Dispatchers.IO) {
                    val page = YouTubeCatalog.channel(resolve())
                    val videoResult = async { runCatching { page.items(false) } }
                    val playlistResult = async { runCatching { page.items(true) } }
                    val videoPage = videoResult.await()
                    val playlistPage = playlistResult.await()
                    if (videoPage.isFailure && playlistPage.isFailure) videoPage.getOrThrow()
                    Triple(page, videoPage.getOrDefault(YouTubeCatalog.Results(failed = true)), playlistPage.getOrDefault(YouTubeCatalog.Results(failed = true)))
                }
                channelContent = content
                nextChannelVideos = videos.next
                nextChannelPlaylists = playlists.next
                _channel.value = YouTubeChannelPage(content.channel, videos.songs.distinctBy(Song::id), playlists.playlists.distinctBy(OnlinePlaylist::id),
                    loading = false, hasMoreVideos = videos.next != null, hasMorePlaylists = playlists.next != null,
                    error = if (videos.failed || playlists.failed) "Algunas publicaciones no se pudieron cargar." else null)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _channel.value = YouTubeChannelPage(preview, loading = false, error = "No se pudo abrir este canal.")
            }
        }
    }

    internal fun retryChannel() { reopenChannel?.invoke() }

    internal fun loadMoreChannel(playlists: Boolean) {
        val current = _channel.value ?: return
        val content = channelContent ?: return
        val next = (if (playlists) nextChannelPlaylists else nextChannelVideos) ?: return
        if (current.loading || current.loadingMore) return
        _channel.value = current.copy(loadingMore = true, error = null)
        channelJob = scope.launch {
            try {
                val page = withContext(Dispatchers.IO) { content.items(playlists, next) }
                if (playlists) nextChannelPlaylists = page.next else nextChannelVideos = page.next
                _channel.value = current.copy(videos = (current.videos + page.songs).distinctBy(Song::id),
                    playlists = (current.playlists + page.playlists).distinctBy(OnlinePlaylist::id),
                    hasMoreVideos = nextChannelVideos != null, hasMorePlaylists = nextChannelPlaylists != null)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _channel.value = current.copy(error = "No se pudieron cargar más publicaciones.")
            }
        }
    }

    internal fun closeChannel() {
        channelJob?.cancel()
        reopenChannel = null
        channelContent = null
        _channel.value = null
    }

    internal suspend fun followingUploads(channels: List<YouTubeChannel>, refresh: Boolean): List<Song> = withContext(Dispatchers.IO) {
        val parallel = Semaphore(3)
        val outcomes = channels.map { channel -> async {
            parallel.withPermit {
                runCatching {
                    val key = "uploads:${channel.url}"
                    val cached = if (refresh) null else memo.read(key, 15 * 60_000)?.optJSONArray("songs")?.songs()
                    cached ?: YouTubeCatalog.channel(channel).items(false).songs.take(10).also {
                        memo.write(key, JSONObject().put("songs", songsJson(it)))
                    }
                }
            }
        } }.awaitAll()
        if (outcomes.isNotEmpty() && outcomes.all { it.isFailure }) outcomes.first().getOrThrow()
        outcomes.flatMap { it.getOrDefault(emptyList()) }.distinctBy(Song::id).sortedByDescending(Song::dateAdded)
    }

    fun rememberSong(song: Song) {
        if (!song.isOnline || _knownTracks.value.firstOrNull() == song) return
        val songs = (listOf(song) + _knownTracks.value).distinctBy { it.id }.take(1000)
        _knownTracks.value = songs
        historyPreferences.edit().putString("saved_tracks", songsJson(songs).toString()).apply()
    }

    fun syncLike(song: Song, liked: Boolean) {
        if (!song.isOnline || !YouTubeAuth.isLoggedIn(context)) return
        val videoId = song.id.removePrefix("yt:")
        scope.launch(Dispatchers.IO) {
            runCatching { YouTubeMusicClient.setLikeStatus(context, videoId, liked) }
        }
    }

    suspend fun relatedVideos(seed: Song): List<Song> = withContext(Dispatchers.IO) {
        val related = relatedTracks(seed).ifEmpty {
            if (seed.artist.isBlank()) emptyList() else OnlineAudio.search("${seed.artist} music").map(::song)
        }
        related.filter { it.mediaUri != seed.mediaUri && _preferences.value.allows(it) }.distinctBy(Song::id)
    }

    internal suspend fun recommendSearchQueue(seed: Song, excludedIds: Set<String> = emptySet()): List<Song> = withContext(Dispatchers.IO) {
        val radio = try {
            val uri = Uri.parse(seed.mediaUri)
            if (OnlineAudio.isOnline(uri)) {
                YouTubeMusicClient.fetchRadioUpNext(context, OnlineAudio.id(uri)).map(::song)
            } else {
                emptyList()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyList()
        }

        val allowedRadio = radio.filter { it.id !in excludedIds && _preferences.value.allows(it) }
        val combined = if (allowedRadio.size >= 6) {
            allowedRadio
        } else {
            val related = try {
                relatedTracks(seed).filter { it.id !in excludedIds && _preferences.value.allows(it) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                emptyList()
            }
            (allowedRadio + related).distinctBy(Song::id)
        }

        val selected = YouTubeSearchQueue.select(seed, combined)
        val artist = YouTubeSearchQueue.artist(seed)
        if (selected.isNotEmpty() || artist.isBlank()) return@withContext selected

        val alternatives = OnlineAudio.search("$artist music").map(::song)
        YouTubeSearchQueue.select(seed, alternatives.filter { it.id !in excludedIds && _preferences.value.allows(it) })
    }

    private fun relatedTracks(seed: Song): List<Song> {
        val uri = Uri.parse(seed.mediaUri)
        val track = OnlineTrack(uri, seed.title, seed.artist, seed.album, OnlineAudio.id(uri), seed.durationMs)
        return OnlineAudio.related(track).map(::song)
    }

    suspend fun findTrack(title: String, artist: String, album: String = "", expectedDurationMs: Long = 0L): Song? = withContext(Dispatchers.IO) {
        val cleanTitle = title.trim()
        val cleanArtist = artist.trim()
        if (cleanTitle.isBlank()) return@withContext null
        val queries = listOfNotNull(
            "$cleanTitle $cleanArtist audio".trim().takeIf { cleanArtist.isNotBlank() },
            "$cleanTitle $cleanArtist".trim()
        ).distinct()
        var best: Song? = null
        var bestScore = Int.MIN_VALUE
        val titleNorm = cleanTitle.lowercase(Locale.ROOT)
        val artistNorm = cleanArtist.lowercase(Locale.ROOT)
        for (query in queries) {
            val candidates = runCatching { OnlineAudio.search(query).map(::song) }.getOrDefault(emptyList())
            for (candidate in candidates.take(10)) {
                var score = 0
                val candTitle = candidate.title.lowercase(Locale.ROOT)
                val candArtist = candidate.artist.lowercase(Locale.ROOT)
                if (candTitle.contains(titleNorm)) score += 40
                if (artistNorm.isNotBlank() && (candArtist.contains(artistNorm) || candTitle.contains(artistNorm))) score += 25
                if (candArtist.endsWith("- topic") || candTitle.contains("official audio") || candTitle.contains("audio oficial")) score += 15
                if (candTitle.contains("cover") || candTitle.contains("karaoke") || candTitle.contains("slowed") || candTitle.contains("sped up")) score -= 35
                if (expectedDurationMs > 0L && candidate.durationMs > 0L) {
                    val diffSec = kotlin.math.abs(candidate.durationMs - expectedDurationMs) / 1000L
                    score += when {
                        diffSec <= 5 -> 35
                        diffSec <= 15 -> 20
                        diffSec <= 30 -> 5
                        diffSec > 90 -> -40
                        else -> -10
                    }
                }
                if (score > bestScore) {
                    bestScore = score
                    best = candidate
                }
            }
            if (best != null && bestScore >= 50) break
        }
        best?.copy(
            title = cleanTitle,
            artist = cleanArtist.ifBlank { best.artist },
            album = album.ifBlank { best.album }
        )
    }

    internal suspend fun discover(category: YouTubeDiscovery, refresh: Boolean): List<Song> =
        discoverQuery("discovery:${category.name}", category.query, refresh)

    private suspend fun discoverQuery(key: String, query: String, refresh: Boolean): List<Song> = withContext(Dispatchers.IO) {
        if (!refresh) {
            val cached = memo.read(key, 30 * 60 * 1000L)?.optJSONArray("songs")?.songs().orEmpty()
            if (cached.isNotEmpty()) return@withContext cached
        }
        val tracks = OnlineAudio.search(query).map(::song).distinctBy { it.id }.take(24)
        if (tracks.isNotEmpty()) memo.write(key, JSONObject().put("songs", songsJson(tracks)))
        tracks
    }

    init { if (YouTubeAuth.hasSavedSession(context)) refreshAccount() }

    private fun cachedAccount(): AccountInfo = runCatching {
        if (!YouTubeAuth.isLoggedIn(context)) return AccountInfo()
        if (profilePreferences.getString("scope", "") != OnlineHomeCache.scope(context)) return AccountInfo(connected = true)
        val json = JSONObject(profilePreferences.getString("profile", "{}") ?: "{}")
        AccountInfo(json.optString("name").ifBlank { "Usuario" }, json.optString("handle"), json.optString("photo").takeIf { it.startsWith("https://") }, true)
    }.getOrDefault(AccountInfo())

    fun login(activity: Activity) { YouTubeAuth.startLogin(activity) { refreshAccount() } }

    fun logout() {
        resetHomeFeed()
        accountJob?.cancel(); homeJob?.cancel(); searchJob?.cancel(); suggestionJob?.cancel()
        homeGeneration++
        searchGeneration++
        nextSearchPage = null
        _accountBusy.value = false
        _account.value = AccountInfo()
        _state.value = OnlineState()
        YouTubeAuth.logout(context) {
            _state.update { it.copy(recentQueries = recentQueries(OnlineHomeCache.scope(context))) }
            loadHome(force = true)
        }
    }

    fun refreshAccount() {
        accountJob?.cancel()
        accountJob = scope.launch {
            _accountBusy.value = true
            try {
                val result = withContext(Dispatchers.IO) {
                    if (!YouTubeAuth.verifySaved(context)) throw IllegalStateException("Vuelve a conectar tu cuenta de YouTube")
                    val accountScope = OnlineHomeCache.scope(context)
                    val json = YouTubeMusicClient.accountProfile(context)
                    if (accountScope != OnlineHomeCache.scope(context)) throw CancellationException()
                    profilePreferences.edit().putString("scope", accountScope).putString("profile", json.toString()).apply()
                    YouTubeAuth.setAccountName(context, json.getString("name"))
                    AccountInfo(json.getString("name"), json.optString("handle"), json.optString("photo").takeIf { it.startsWith("https://") }, true)
                }
                _account.value = result
                resetHomeFeed()
                _state.update { it.copy(accountError = null, recentQueries = recentQueries(OnlineHomeCache.scope(context))) }
                loadHome(force = true)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                if (!YouTubeAuth.isLoggedIn(context)) _account.value = AccountInfo()
                _state.update { it.copy(accountError = error.message ?: "No se pudo actualizar el perfil") }
            } finally { _accountBusy.value = false }
        }
    }

    fun loadHome(force: Boolean = false) {
        if (homeJob?.isActive == true && !force) return
        homeJob?.cancel()
        val generation = ++homeGeneration
        val accountScope = OnlineHomeCache.scope(context)
        homeJob = scope.launch {
            _state.update { it.copy(loadingHome = true, homeError = null) }
            try {
                val cached = withContext(Dispatchers.IO) { OnlineHomeCache.read(context, accountScope) }
                if (accountScope != OnlineHomeCache.scope(context)) return@launch
                if (cached != null) {
                    publishHome(cached)
                    if (!force && System.currentTimeMillis() - cached.created < 15 * 60_000) return@launch
                }
                val fresh = withContext(Dispatchers.IO) {
                    val home = YouTubeMusicClient.fetchHome(context)
                    val playlists = if (YouTubeAuth.isLoggedIn(context)) YouTubeMusicClient.fetchUserPlaylists(context) else emptyList()
                    OnlineHomeCache.Snapshot(accountScope, System.currentTimeMillis(), playlists, home).also {
                        if (accountScope == OnlineHomeCache.scope(context)) { OnlineHomeCache.remember(it); OnlineHomeCache.write(context, it) }
                    }
                }
                if (accountScope == OnlineHomeCache.scope(context)) publishHome(fresh)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                if (_account.value.connected && !YouTubeAuth.isLoggedIn(context)) {
                    _account.value = AccountInfo()
                    _state.update { it.copy(shelves = emptyList(), playlists = emptyList(), cacheAvailable = false,
                        homeError = "Vuelve a conectar tu cuenta de YouTube") }
                } else _state.update { it.copy(homeError = error.message ?: "No se pudo cargar YouTube") }
            }
            finally { if (generation == homeGeneration) _state.update { it.copy(loadingHome = false) } }
        }
    }

    private fun publishHome(snapshot: OnlineHomeCache.Snapshot) {
        _state.update { it.copy(
            shelves = snapshot.sections.map { shelf -> OnlineShelf(shelf.title, shelf.songs.map(::song), shelf.playlists.map(::playlist)) },
            playlists = snapshot.playlists.map(::playlist), cacheAvailable = true, homeError = null
        ) }
    }

    fun changeQuery(value: String) {
        _state.update { it.copy(query = value.take(200)) }
        suggestionJob?.cancel()
        val query = value.trim().take(200)
        val accountScope = OnlineHomeCache.scope(context)
        _state.update { it.copy(suggestions = recentQueries(accountScope).filter { recent -> recent.startsWith(query, true) }.take(6)) }
        if (query.length < 2 || query.contains("://")) return
        suggestionJob = scope.launch {
            delay(280)
            try {
                val values = withContext(Dispatchers.IO) {
                    memo.read("suggest:$query", 24 * 60 * 60_000L)?.optJSONArray("values")?.strings()
                        ?: OnlineAudio.suggestions(query).also { memo.write("suggest:$query", JSONObject().put("values", JSONArray(it))) }
                }
                if (_state.value.query.trim() == query && accountScope == OnlineHomeCache.scope(context)) {
                    _state.update { it.copy(suggestions = (recentQueries(accountScope).filter { recent -> recent.startsWith(query, true) } + values).distinct().take(8)) }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Recent searches remain available offline. */ }
        }
    }

    fun search(value: String = _state.value.query) {
        val query = value.trim().take(200)
        if (query.isBlank()) return
        YouTubeCatalog.playlistLink(query)?.let { openPlaylist(it); return }
        YouTubeCatalog.channelLink(query)?.let { openChannel(it); return }
        val directVideo = query.startsWith("https://") || query.startsWith("http://")
        val type = if (directVideo) YouTubeSearchType.VIDEOS else _state.value.searchType
        activeSearchType = type
        suggestionJob?.cancel(); searchJob?.cancel()
        val generation = ++searchGeneration
        nextSearchPage = null
        val accountScope = OnlineHomeCache.scope(context)
        _state.update { it.copy(query = query, searchType = type, suggestions = emptyList(), results = emptyList(), searching = true,
            resultChannels = emptyList(), resultPlaylists = emptyList(),
            showingResults = true, resultTitle = query, correctedQuery = "", searchError = null,
            activePlaylist = null, loadingMore = false, hasMoreResults = false, moreError = null) }
        rememberQuery(accountScope, query)
        searchJob = scope.launch {
            try {
                if (!directVideo && type in listOf(YouTubeSearchType.SONGS, YouTubeSearchType.VIDEOS)) {
                    val saved = withContext(Dispatchers.IO) { memo.read(searchCacheKey(query, type), 5 * 60_000) }
                    if (generation != searchGeneration || accountScope != OnlineHomeCache.scope(context)) return@launch
                    val cachedSongs = saved?.optJSONArray("songs")?.songs().orEmpty()
                    if (cachedSongs.isNotEmpty()) {
                        _state.update { it.copy(results = cachedSongs, correctedQuery = saved?.optString("corrected").orEmpty()) }
                    }
                }
                val result = withContext(Dispatchers.IO) {
                    val page = if (directVideo) {
                        YouTubeCatalog.Results(songs = OnlineAudio.searchPage(query).songs.map(::song))
                    } else {
                        YouTubeCatalog.search(query, type)
                    }
                    if (page.songs.isNotEmpty()) memo.write(searchCacheKey(query, type),
                        JSONObject().put("corrected", page.corrected).put("songs", songsJson(page.songs)))
                    page
                }
                if (generation != searchGeneration || accountScope != OnlineHomeCache.scope(context)) return@launch
                nextSearchPage = result.next
                _state.update { it.copy(results = result.songs.distinctBy(Song::id),
                    resultChannels = result.channels.distinctBy(YouTubeChannel::url),
                    resultPlaylists = result.playlists.distinctBy(OnlinePlaylist::id),
                    correctedQuery = result.corrected, hasMoreResults = result.next != null) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                val saved = withContext(Dispatchers.IO) { memo.read(searchCacheKey(query, type), 30 * 60_000) }
                if (generation != searchGeneration || accountScope != OnlineHomeCache.scope(context)) return@launch
                val cachedSongs = saved?.optJSONArray("songs")?.songs().orEmpty()
                _state.update {
                    it.copy(results = cachedSongs, correctedQuery = saved?.optString("corrected").orEmpty(),
                        searchError = if (cachedSongs.isNotEmpty()) "Mostrando resultados guardados. Reintenta para actualizar." else
                            error.message ?: "No se pudo buscar en YouTube")
                }
            }
            finally { if (generation == searchGeneration) _state.update { it.copy(searching = false) } }
        }
    }

    internal fun selectSearchType(type: YouTubeSearchType) {
        val current = _state.value
        if (type == current.searchType) return
        _state.update { it.copy(searchType = type) }
        val query = current.query.ifBlank { current.resultTitle.takeIf { current.activePlaylist == null }.orEmpty() }
        if (query.isNotBlank() && !query.contains("://")) search(query)
    }

    private fun searchCacheKey(query: String, type: YouTubeSearchType) =
        if (type == YouTubeSearchType.VIDEOS) "search:$query" else "search:${type.name}:$query"

    fun searchMore() {
        val current = _state.value
        val page = nextSearchPage ?: return
        if (current.searching || current.loadingMore || !current.hasMoreResults) return
        val generation = searchGeneration
        val accountScope = OnlineHomeCache.scope(context)
        val type = activeSearchType
        _state.update { it.copy(loadingMore = true, moreError = null) }
        searchJob = scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    current.activePlaylist?.publicUrl?.let { YouTubeCatalog.playlist(it, page) }
                        ?: YouTubeCatalog.search(current.resultTitle, type, page)
                }
                if (generation != searchGeneration || accountScope != OnlineHomeCache.scope(context)) return@launch
                nextSearchPage = result.next
                _state.update { it.copy(results = if (current.activePlaylist == null) (it.results + result.songs).distinctBy(Song::id) else it.results + result.songs,
                    resultChannels = (it.resultChannels + result.channels).distinctBy(YouTubeChannel::url),
                    resultPlaylists = (it.resultPlaylists + result.playlists).distinctBy(OnlinePlaylist::id),
                    hasMoreResults = result.next != null) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                if (generation == searchGeneration) _state.update { it.copy(moreError = error.message ?: "No se pudieron cargar más resultados") }
            } finally {
                if (generation == searchGeneration) _state.update { it.copy(loadingMore = false) }
            }
        }
    }

    fun openPlaylist(value: OnlinePlaylist) {
        searchJob?.cancel(); suggestionJob?.cancel()
        val generation = ++searchGeneration
        nextSearchPage = null
        val accountScope = OnlineHomeCache.scope(context)
        _state.update { it.copy(showingResults = true, query = "", results = emptyList(), searching = true,
            resultChannels = emptyList(), resultPlaylists = emptyList(),
            suggestions = emptyList(), resultTitle = value.title, correctedQuery = "", searchError = null,
            activePlaylist = value, loadingMore = false, hasMoreResults = false, moreError = null) }
        searchJob = scope.launch {
            try {
                val page = withContext(Dispatchers.IO) {
                    value.publicUrl?.let { return@withContext YouTubeCatalog.playlist(it) }
                    val key = "playlist:$accountScope:${value.id}"
                    val songs = memo.read(key, 15 * 60_000)?.optJSONArray("songs")?.songs()
                        ?: YouTubeMusicClient.fetchPlaylistTracks(context, value.id).map(::song).also {
                            memo.write(key, JSONObject().put("songs", songsJson(it)))
                        }
                    YouTubeCatalog.Results(songs = songs)
                }
                if (generation == searchGeneration && accountScope == OnlineHomeCache.scope(context)) {
                    nextSearchPage = page.next
                    _state.update { it.copy(results = page.songs, hasMoreResults = page.next != null,
                        activePlaylist = page.title?.let { name -> value.copy(title = name) } ?: value) }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                if (generation == searchGeneration) _state.update { it.copy(searchError = error.message ?: "No se pudo cargar la lista") }
            }
            finally { if (generation == searchGeneration) _state.update { it.copy(searching = false) } }
        }
    }

    fun clearSearch() {
        searchGeneration++
        searchJob?.cancel()
        suggestionJob?.cancel()
        nextSearchPage = null
        _state.update { it.copy(query = "", showingResults = false, suggestions = emptyList(), results = emptyList(),
            resultChannels = emptyList(), resultPlaylists = emptyList(),
            resultTitle = "", correctedQuery = "", searching = false, searchError = null, activePlaylist = null,
            loadingMore = false, hasMoreResults = false, moreError = null) }
    }
    fun retrySearch() {
        val current = _state.value
        current.activePlaylist?.let(::openPlaylist) ?: search(current.resultTitle)
    }
    fun removeRecentQuery(value: String) {
        val key = OnlineHomeCache.scope(context)
        val updated = recentQueries(key).filterNot { it.equals(value, ignoreCase = true) }
        historyPreferences.edit().putString(key, JSONArray(updated).toString()).apply()
        _state.update { current ->
            current.copy(
                recentQueries = updated,
                suggestions = current.suggestions.filterNot { it.equals(value, ignoreCase = true) }
            )
        }
    }
    fun clearRecentQueries() {
        val key = OnlineHomeCache.scope(context)
        historyPreferences.edit().putString(key, "[]").apply()
        _state.update { current ->
            val removed = current.recentQueries.mapTo(mutableSetOf()) { it.lowercase(Locale.ROOT) }
            current.copy(
                recentQueries = emptyList(),
                suggestions = current.suggestions.filterNot { it.lowercase(Locale.ROOT) in removed }
            )
        }
    }
    private fun recentQueries(key: String): List<String> = runCatching { JSONArray(historyPreferences.getString(key, "[]")).strings() }.getOrDefault(emptyList())
    private fun rememberQuery(key: String, value: String) {
        val updated = (listOf(value) + recentQueries(key)).distinct().take(20)
        historyPreferences.edit().putString(key, JSONArray(updated).toString()).apply()
        _state.update { it.copy(recentQueries = updated) }
    }
    private fun playlist(value: YouTubeMusicClient.PlaylistItem) =
        OnlinePlaylist(value.id, value.title, value.subtitle, YouTubeArtworkUrl.upgrade(value.thumbnailUrl) ?: value.thumbnailUrl)
    private fun song(value: OnlineTrack) = Song("yt:${value.uri.lastPathSegment}", value.title, value.artist, value.album, value.duration,
        value.uri.toString(), YouTubeArtworkUrl.upgrade(OnlineAudio.imageUrl(value.uri)), format = AudioFormat.M4A, sampleRateHz = 0, bitDepth = 0)
    private fun JSONArray.strings() = (0 until length()).map { optString(it) }.filter { it.isNotBlank() }
    private fun songsJson(songs: List<Song>) = JSONArray().apply { songs.forEach {
        put(JSONObject().put("id", it.id).put("title", it.title).put("artist", it.artist).put("duration", it.durationMs).put("uri", it.mediaUri).put("art", it.artworkUri.orEmpty()).put("date", it.dateAdded))
    } }
    private fun JSONArray.songs() = (0 until length()).mapNotNull { index ->
        runCatching { val row = getJSONObject(index); val uri = row.getString("uri"); require(uri.startsWith("yangyoutube://"));
            Song(row.getString("id"), row.getString("title"), row.getString("artist"), "YouTube", row.optLong("duration"), uri,
                YouTubeArtworkUrl.upgrade(row.optString("art")), format = AudioFormat.M4A, sampleRateHz = 0, bitDepth = 0, dateAdded = row.optLong("date"))
        }.getOrNull()
    }

    companion object {
        private const val KEY_LAST_FEATURED = "last_featured_id"
        private const val KEY_LAST_DISCOVERY_QUERY = "last_discovery_query"
        internal val DISCOVERY_QUERIES = listOf(
            "música nueva éxitos 2025",
            "canciones populares audio oficial",
            "éxitos pop rock indie audio oficial",
            "música latina éxitos recientes",
            "top canciones recomendadas"
        )

        internal fun selectFeaturedSong(
            candidates: List<Song>,
            recentIds: Set<String>,
            lastFeaturedId: String?,
            random: kotlin.random.Random = kotlin.random.Random.Default
        ): Song? {
            val unique = candidates.distinctBy(Song::id)
            if (unique.isEmpty()) return null
            val fresh = unique.filter { it.id !in recentIds && it.id != lastFeaturedId }
            val pool = fresh.ifEmpty { unique.filter { it.id != lastFeaturedId } }.ifEmpty { unique }
            val top = pool.take(6)
            return top[random.nextInt(top.size)]
        }

        internal fun selectMusicSeeds(
            history: List<YouTubeHistoryItem>,
            random: kotlin.random.Random = kotlin.random.Random.Default
        ): List<Song> {
            val music = history.asSequence()
                .map { it.song }
                .filter { it.isOnline && (it.durationMs == 0L || it.durationMs < 480_000L) }
                .distinctBy(Song::id)
                .toList()
            if (music.isEmpty()) return emptyList()

            val selected = mutableListOf<Song>()
            val usedArtists = mutableSetOf<String>()
            fun tryAdd(song: Song): Boolean {
                val artistKey = song.artist.trim().lowercase(Locale.ROOT)
                if (artistKey.isNotEmpty() && artistKey in usedArtists) return false
                selected.add(song)
                if (artistKey.isNotEmpty()) usedArtists.add(artistKey)
                return true
            }

            // Pick 1 from the 3 most recent music tracks.
            music.take(3).shuffled(random).firstOrNull(::tryAdd)
            // Pick up to 2 more from the remaining top 20 history tracks, max 1 per artist.
            for (candidate in music.drop(1).take(20).shuffled(random)) {
                if (selected.size >= 3) break
                tryAdd(candidate)
            }
            return selected
        }

        private fun interleaveDistinct(lists: List<List<Song>>): List<Song> {
            val result = mutableListOf<Song>()
            val seen = mutableSetOf<String>()
            val maxLen = lists.maxOfOrNull { it.size } ?: 0
            for (i in 0 until maxLen) {
                for (list in lists) {
                    val song = list.getOrNull(i) ?: continue
                    if (seen.add(song.id)) result.add(song)
                }
            }
            return result
        }
    }
}

private class CatalogMemo(context: Context) {
    private val directory = context.cacheDir.resolve("online_catalog_v1").apply { mkdirs() }
    private fun file(key: String): File = directory.resolve(MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
        .joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 255) } + ".json")
    fun read(key: String, ttl: Long): JSONObject? = runCatching {
        val file = file(key)
        if (!file.isFile || file.length() > 3 * 1024 * 1024 || System.currentTimeMillis() - file.lastModified() > ttl) null else JSONObject(file.readText())
    }.getOrNull()
    @Synchronized fun write(key: String, value: JSONObject) {
        runCatching {
            val json = value.toString(); if (json.length > 1_500_000) return
            val target = file(key); val temporary = directory.resolve(target.name + ".tmp")
            temporary.writeText(json); if (!temporary.renameTo(target)) temporary.delete()
            val files = directory.listFiles().orEmpty().filter { it.extension == "json" }.sortedByDescending { it.lastModified() }
            var total = 0L
            files.forEachIndexed { index, cached -> total += cached.length(); if (index >= 80 || total > 12 * 1024 * 1024) cached.delete() }
        }
    }
}
