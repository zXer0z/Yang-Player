package com.yang.player.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.yang.player.model.Song
import com.yang.player.online.*
import com.yang.player.ui.components.*
import com.yang.player.ui.theme.LocalArtworkAccent
import com.yang.player.ui.theme.LocalOverlaySurface
import com.yang.player.ui.theme.SurfaceCard
import com.yang.player.ui.theme.TextMuted
import com.yang.player.ui.theme.TextWhite
import kotlinx.coroutines.CancellationException
import java.time.LocalTime

private enum class HomePage(val title: String, val chipLabel: String) {
    HISTORY("Historial", "Historial"),
    LATER("Ver más tarde", "Más tarde"),
    PLAYLISTS("Tus playlists", "Playlists"),
    UPLOADS("Novedades de tus canales", "Canales")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun YouTubeHomeScreen(
    online: OnlineCoordinator,
    history: List<YouTubeHistoryItem>,
    bottomPadding: Dp,
    sourceSelector: @Composable () -> Unit,
    onSearch: (String?) -> Unit,
    onAccount: () -> Unit,
    onPlay: (Song) -> Unit,
    onResume: (YouTubeHistoryItem) -> Unit,
    onPlaylist: (OnlinePlaylist) -> Unit,
    onFeedback: (Song, Boolean) -> Unit,
    currentSongId: String? = null,
    isPlaying: Boolean = false,
    onPlayToggle: (Song) -> Unit = onPlay
) {
    val state by online.state.collectAsState()
    val account by online.account.collectAsState()
    val preferences by online.preferences.collectAsState()
    val accent = LocalArtworkAccent.current
    var page by rememberSaveable { mutableStateOf<HomePage?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    val listState = rememberLazyListState()
    var discovery by remember { mutableStateOf(emptyList<Song>()) }
    var uploads by remember { mutableStateOf(emptyList<Song>()) }
    var discoveryBusy by remember { mutableStateOf(false) }
    var uploadsBusy by remember { mutableStateOf(false) }
    var discoveryError by remember { mutableStateOf(false) }
    var uploadsError by remember { mutableStateOf(false) }
    val pinnedHistory = remember(online, account.handle, account.connected, refresh) { online.homeHistory(history) }
    val videoSeed = pinnedHistory.firstOrNull { it.song.durationMs >= 480_000L }?.song
    val videoPicks by rememberYouTubePicks(online, videoSeed, music = false, refresh)
    val musicPicks by produceState(emptyList<Song>(), online, pinnedHistory, refresh) {
        value = try {
            online.homeMusicPicks(pinnedHistory)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyList()
        }
    }
    val shelfSongs = remember(state.shelves, preferences) {
        state.shelves.flatMap { it.songs }.filter(preferences::allows).distinctBy(Song::id)
    }
    val recentIds = remember(pinnedHistory) {
        pinnedHistory.take(12).mapTo(mutableSetOf()) { it.song.id }
    }
    val savedIds = remember(preferences.watchLater) { preferences.watchLater.mapTo(mutableSetOf(), Song::id) }

    BackHandler(page != null) { page = null }
    LaunchedEffect(online) { online.loadHome() }
    LaunchedEffect(page) { listState.scrollToItem(0) }
    LaunchedEffect(online, refresh) {
        discoveryBusy = true
        discoveryError = false
        try {
            discovery = online.homeDiscovery()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            discoveryError = true
        } finally {
            discoveryBusy = false
        }
    }
    LaunchedEffect(online, preferences.following, refresh) {
        if (preferences.following.isEmpty()) {
            uploads = emptyList()
            uploadsError = false
            return@LaunchedEffect
        }
        uploadsBusy = true
        uploadsError = false
        try {
            uploads = online.followingUploads(preferences.following, refresh > 0)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            uploadsError = true
        } finally {
            uploadsBusy = false
        }
    }

    val reload = { online.resetHomeFeed(); refresh++; online.loadHome(force = true) }
    val greeting = when (LocalTime.now().hour) {
        in 6..11 -> "Buenos días,"
        in 12..18 -> "Buenas tardes,"
        else -> "Buenas noches,"
    }
    val visibleUploads = uploads.filter(preferences::allows)
    val recommendationMenu: @Composable (Song) -> Unit = { song ->
        YouTubeItemMenu(song, song.id in savedIds, online::toggleWatchLater, onFeedback)
    }
    val savedMenu: @Composable (Song) -> Unit = { song ->
        YouTubeItemMenu(song, song.id in savedIds, online::toggleWatchLater)
    }

    val pullState = rememberPullToRefreshState()
    val refreshing = state.loadingHome || discoveryBusy || uploadsBusy
    PullToRefreshBox(
        isRefreshing = refreshing, onRefresh = reload, modifier = Modifier.fillMaxSize(), state = pullState,
        indicator = {
            PullToRefreshDefaults.Indicator(state = pullState, isRefreshing = refreshing,
                modifier = Modifier.align(Alignment.TopCenter), containerColor = LocalOverlaySurface.current, color = accent)
        }
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = 8.dp, bottom = bottomPadding),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            val openPage = page
            if (openPage != null) {
                item("back") {
                    Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { page = null }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Volver a Inicio", tint = TextWhite) }
                        Text(openPage.title, color = TextWhite, fontSize = 23.sp, fontWeight = FontWeight.Bold)
                    }
                }
                when (openPage) {
                    HomePage.HISTORY -> {
                        if (history.isEmpty()) item { HomeMessage("Aquí aparecerán los videos y canciones que reproduzcas en Yang.") }
                        items(history, key = { it.song.id }) { item ->
                            val song = item.song
                            YouTubeBrowseRow(
                                song.title, if (item.resumable) "Reanudar en ${youtubeTime(item.positionMs)} · ${song.artist}" else song.artist,
                                song.artworkUri, onClick = { if (item.resumable) onResume(item) else onPlay(song) },
                                modifier = Modifier.padding(horizontal = 20.dp), song = song, actions = { savedMenu(song) }
                            )
                        }
                    }
                    HomePage.LATER -> {
                        if (preferences.watchLater.isEmpty()) item { HomeMessage("Guarda videos y canciones desde su menú de opciones.") }
                        youtubeSongList(preferences.watchLater, onPlay, savedMenu)
                    }
                    HomePage.PLAYLISTS -> {
                        if (state.playlists.isEmpty()) item { HomeMessage("Conecta tu cuenta para mostrar tus playlists.", "Conectar", onAccount) }
                        items(state.playlists, key = { it.id }) { playlist ->
                            YouTubeBrowseRow(playlist.title, playlist.subtitle, playlist.image, { onPlaylist(playlist) }, Modifier.padding(horizontal = 20.dp))
                        }
                    }
                    HomePage.UPLOADS -> {
                        if (visibleUploads.isEmpty() && !uploadsBusy) item { HomeMessage("Aún no hay videos de los canales que sigues.") }
                        youtubeSongList(visibleUploads, onPlay, recommendationMenu)
                    }
                }
                return@LazyColumn
            }

            item("header") { HomeHeader(if (account.connected) account.name else "YouTube", greeting, account.avatar, onAccount) }
            item("sources") { sourceSelector() }
            item("library_chips") {
                val destinations = buildList {
                    add(null)
                    add(HomePage.HISTORY)
                    add(HomePage.LATER)
                    add(HomePage.PLAYLISTS)
                    if (preferences.following.isNotEmpty()) add(HomePage.UPLOADS)
                }
                YouTubeHomeChipsRow(
                    destinations = destinations,
                    selected = page,
                    onSelect = { destination ->
                        if (destination == HomePage.PLAYLISTS && !account.connected) onAccount() else page = destination
                    }
                )
            }
            val featuredCandidates = (shelfSongs + musicPicks + discovery).filter(preferences::allows).distinctBy(Song::id)
            val featured = online.featuredHomeSong(featuredCandidates, recentIds)?.takeIf(preferences::allows)
            val heroSongs = buildList {
                if (featured != null) add(featured)
                addAll(featuredCandidates.filter { it.id != featured?.id && it.id !in recentIds })
                addAll(featuredCandidates.filter { it.id != featured?.id })
            }.distinctBy(Song::id).take(5)
            if (heroSongs.isNotEmpty()) item("featured") {
                HeroContinueListeningCarousel(
                    featuredSongs = heroSongs,
                    currentPlayingSongId = currentSongId,
                    isPlaying = isPlaying,
                    onSongClick = onPlay,
                    onPlayToggle = onPlayToggle
                )
            }
            val heroIds = heroSongs.mapTo(mutableSetOf(), Song::id)
            val listeningPool = (musicPicks + shelfSongs + discovery)
                .filter(preferences::allows)
                .distinctBy(Song::id)
            val listeningWithoutAllHero = listeningPool.filter { it.id !in heroIds }
            val listening = (if (listeningWithoutAllHero.size >= 6) listeningWithoutAllHero else listeningPool.filter { it.id != heroSongs.firstOrNull()?.id })
                .take(12)
            item("listening_title") { YouTubeSectionTitle("Para escuchar") }
            if (listening.isNotEmpty()) {
                item("listening_cards") { YouTubeMusicCards(listening, currentSongId, onPlay, recommendationMenu) }
            } else if (!discoveryBusy && !state.loadingHome) {
                item("listening_empty") {
                    HomeMessage(
                        if (discoveryError) "No se pudieron cargar las sugerencias." else "Busca una canción para empezar.",
                        if (discoveryError) "Reintentar" else "Buscar",
                        if (discoveryError) reload else { { onSearch(null) } }
                    )
                }
            }
            state.shelves.take(6).forEachIndexed { index, shelf ->
                val visibleSongs = shelf.songs.filter(preferences::allows)
                val visiblePlaylists = shelf.playlists
                if (visibleSongs.isNotEmpty()) {
                    item("shelf_${index}_${shelf.title}") {
                        YouTubeSectionTitle(shelf.title)
                        YouTubeMusicCards(visibleSongs.take(12), currentSongId, onPlay, recommendationMenu)
                    }
                } else if (visiblePlaylists.isNotEmpty()) {
                    item("shelf_${index}_${shelf.title}") {
                        YouTubeSectionTitle(shelf.title)
                        YouTubePlaylistCards(visiblePlaylists.take(10), onPlaylist)
                    }
                }
            }
            item("playlists_title") {
                YouTubeSectionTitle("Tus playlists", "Ver todas") {
                    if (account.connected) page = HomePage.PLAYLISTS else onAccount()
                }
            }
            item("playlists") {
                if (state.playlists.isNotEmpty()) {
                    YouTubePlaylistCards(state.playlists.take(8), onPlaylist)
                } else if (!state.loadingHome) {
                    HomeMessage(
                        if (account.connected) "Aquí aparecerán tus playlists de YouTube." else "Conecta tu cuenta para ver tus playlists.",
                        if (account.connected) "Actualizar" else "Conectar",
                        if (account.connected) reload else onAccount
                    )
                }
            }
            if (preferences.following.isNotEmpty()) {
                item("following_title") {
                    YouTubeSectionTitle("Tus canales", "Ver todo") { page = HomePage.UPLOADS }
                }
                youtubeSongList(visibleUploads.take(3), onPlay, recommendationMenu, "uploads")
                if (uploadsError) item("uploads_error") {
                    HomeMessage("No se pudieron actualizar los canales.", "Reintentar", reload)
                }
            }
            val watching = videoPicks.filter(preferences::allows).take(6)
            if (watching.isNotEmpty()) item("watching") {
                YouTubeSectionTitle("Para ver")
                YouTubeCards(watching, onPlay, recommendationMenu)
            }

        }
    }
}

@Composable
private fun rememberYouTubePicks(online: OnlineCoordinator, seed: Song?, music: Boolean, refresh: Int): State<List<Song>> =
    produceState(emptyList(), online, seed?.id, refresh) {
        value = emptyList()
        if (seed != null) {
            try {
                value = online.homePicks(seed, music)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                value = emptyList()
            }
        }
    }

private fun androidx.compose.foundation.lazy.LazyListScope.youtubeSongList(
    songs: List<Song>, onPlay: (Song) -> Unit, actions: @Composable (Song) -> Unit, keyPrefix: String = "song"
) {
    items(songs, key = { "$keyPrefix:${it.id}" }) { song ->
        YouTubeBrowseRow(song.title, song.artist, song.artworkUri, { onPlay(song) }, Modifier.padding(horizontal = 20.dp), song = song, actions = { actions(song) })
    }
}

@Composable
private fun YouTubeSectionTitle(title: String, action: String = "", subtitle: String? = null, onAction: (() -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 8.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = TextWhite, fontSize = 21.sp, fontWeight = FontWeight.Bold)
            if (subtitle != null) Text(subtitle, color = TextMuted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (onAction != null) TextButton(onClick = onAction) { Text(action, color = LocalArtworkAccent.current) }
    }
}

@Composable
private fun YouTubeHomeChipsRow(
    destinations: List<HomePage?>,
    selected: HomePage?,
    onSelect: (HomePage?) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        destinations.forEach { destination ->
            val isSelected = destination == selected
            val backgroundColor by animateColorAsState(
                targetValue = if (isSelected) Color.White.copy(alpha = 0.92f) else Color.White.copy(alpha = 0.07f),
                animationSpec = tween(220),
                label = "yt_chip_bg"
            )
            val textColor by animateColorAsState(
                targetValue = if (isSelected) Color(0xFF101216) else Color.White.copy(alpha = 0.65f),
                animationSpec = tween(220),
                label = "yt_chip_text"
            )
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .background(backgroundColor)
                    .clickable { onSelect(destination) }
                    .padding(horizontal = 18.dp, vertical = 9.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = destination?.chipLabel ?: "Todo",
                    color = textColor,
                    fontSize = 14.sp,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium
                )
            }
        }
    }
}

@Composable
private fun YouTubeMusicCards(
    songs: List<Song>,
    currentSongId: String?,
    onPlay: (Song) -> Unit,
    actions: @Composable (Song) -> Unit
) {
    LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        itemsIndexed(songs.distinctBy(Song::id), key = { _, song -> song.id }) { index, song ->
            YouTubeMusicCard(
                song = song,
                isCurrent = song.id == currentSongId,
                modifier = Modifier.width(148.dp).enterMotion(song.id, (index % 4) * 45),
                onPlay = { onPlay(song) },
                action = { actions(song) }
            )
        }
    }
}

@Composable
private fun YouTubeMusicCard(
    song: Song,
    isCurrent: Boolean,
    modifier: Modifier,
    onPlay: () -> Unit,
    action: @Composable (() -> Unit)? = null
) {
    val accent = LocalArtworkAccent.current
    Column(modifier.clip(RoundedCornerShape(16.dp)).clickable(onClick = onPlay)) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(16.dp))
                .background(Color.White.copy(alpha = 0.055f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                Icons.Rounded.MusicNote,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.18f),
                modifier = Modifier.size(34.dp)
            )
            AsyncImage(
                model = song.artworkUri,
                contentDescription = song.title,
                modifier = Modifier.matchParentSize(),
                contentScale = ContentScale.Crop
            )
            if (isCurrent) {
                Box(
                    Modifier
                        .align(Alignment.BottomEnd)
                        .padding(8.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color.Black.copy(alpha = 0.72f))
                        .padding(4.dp)
                ) {
                    Icon(
                        Icons.Rounded.GraphicEq,
                        contentDescription = "Reproduciendo",
                        tint = accent,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(start = 2.dp, top = 6.dp), verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f).padding(top = 2.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    song.title,
                    color = if (isCurrent) accent else TextWhite,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    song.artist,
                    color = TextMuted,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            action?.invoke()
        }
    }
}

@Composable
private fun YouTubeCards(songs: List<Song>, onPlay: (Song) -> Unit, actions: @Composable (Song) -> Unit) {
    LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        itemsIndexed(songs.distinctBy(Song::id), key = { _, song -> song.id }) { index, song ->
            YouTubeCard(song, Modifier.width(176.dp).enterMotion(song.id, (index % 4) * 45), song.artist, { onPlay(song) }) { actions(song) }
        }
    }
}

@Composable
private fun YouTubeCard(song: Song, modifier: Modifier, subtitle: String, onPlay: () -> Unit, action: @Composable (() -> Unit)? = null) {
    Column(modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onPlay)) {
        YouTubeThumbnail(song, Modifier.fillMaxWidth().aspectRatio(16f / 9f))
        Row(Modifier.fillMaxWidth().padding(start = 3.dp, top = 4.dp), verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f).padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(song.title, color = TextWhite, fontWeight = FontWeight.Medium, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(subtitle, color = TextMuted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            action?.invoke()
        }
    }
}

@Composable
private fun YouTubePlaylistCards(playlists: List<OnlinePlaylist>, onPlaylist: (OnlinePlaylist) -> Unit) {
    LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        items(playlists.distinctBy(OnlinePlaylist::id), key = { it.id }) { playlist ->
            Column(Modifier.width(132.dp).clip(RoundedCornerShape(20.dp)).clickable { onPlaylist(playlist) }) {
                AsyncImage(playlist.image, null, Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(20.dp))
                    .background(SurfaceCard), contentScale = ContentScale.Crop)
                Text(playlist.title, Modifier.padding(top = 6.dp), color = TextWhite, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun HomeMessage(text: String, action: String? = null, onAction: () -> Unit = {}) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
        Text(text, color = TextMuted, fontSize = 14.sp)
        if (action != null) TextButton(onClick = onAction) { Text(action, color = LocalArtworkAccent.current) }
    }
}
