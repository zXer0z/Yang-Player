package com.yang.player.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Search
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
import androidx.compose.ui.platform.LocalClipboardManager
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

private enum class HomeType(val title: String) { FOR_YOU("Para ti"), MUSIC("Música"), VIDEOS("Videos"), FOLLOWING("Siguiendo") }
private enum class HomePage(val title: String) { HISTORY("Historial"), LATER("Ver más tarde"), PLAYLISTS("Tus playlists"), UPLOADS("Novedades de tus canales") }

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
    onFeedback: (Song, Boolean) -> Unit
) {
    val state by online.state.collectAsState()
    val account by online.account.collectAsState()
    val preferences by online.preferences.collectAsState()
    val clipboard = LocalClipboardManager.current
    val accent = LocalArtworkAccent.current
    var type by rememberSaveable { mutableStateOf(HomeType.FOR_YOU) }
    var page by rememberSaveable { mutableStateOf<HomePage?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    val listState = rememberLazyListState()
    var discovery by remember { mutableStateOf(emptyList<Song>()) }
    var uploads by remember { mutableStateOf(emptyList<Song>()) }
    var discoveryBusy by remember { mutableStateOf(false) }
    var uploadsBusy by remember { mutableStateOf(false) }
    var discoveryError by remember { mutableStateOf(false) }
    var uploadsError by remember { mutableStateOf(false) }
    val videoSeed = history.firstOrNull { it.song.durationMs >= 480_000L }?.song
    val musicSeed = history.firstOrNull { it.song.durationMs in 1L until 480_000L }?.song
    val videoPicks by rememberYouTubePicks(online, videoSeed, music = false, refresh)
    val musicPicks by rememberYouTubePicks(online, musicSeed, music = true, refresh)
    val recentlyPlayed = remember(history) { history.take(20).mapTo(mutableSetOf()) { it.song.id } }
    val savedIds = remember(preferences.watchLater) { preferences.watchLater.mapTo(mutableSetOf(), Song::id) }

    BackHandler(page != null) { page = null }
    LaunchedEffect(online) { online.loadHome() }
    LaunchedEffect(page, type) { listState.scrollToItem(0) }
    LaunchedEffect(online, type, refresh) {
        if (type == HomeType.FOLLOWING) return@LaunchedEffect
        discovery = emptyList()
        discoveryBusy = true
        discoveryError = false
        try {
            discovery = online.discover(if (type == HomeType.VIDEOS) YouTubeDiscovery.VIDEOS else YouTubeDiscovery.MUSIC, refresh > 0)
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

    val reload = { refresh++; online.loadHome(force = true) }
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
            item("search") {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 20.dp).clip(CircleShape)
                        .background(TextWhite.copy(alpha = .075f)).padding(end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        Modifier.weight(1f).clickable { onSearch(null) }.heightIn(min = 48.dp).padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(Icons.Rounded.Search, null, tint = accent)
                        Text("Buscar en YouTube", color = TextWhite.copy(alpha = .82f), fontSize = 14.sp)
                    }
                    IconButton(onClick = {
                        val link = clipboard.getText()?.text?.trim()?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
                        onSearch(link)
                    }) { Icon(Icons.Rounded.ContentPaste, "Pegar enlace de YouTube", tint = accent, modifier = Modifier.size(21.dp)) }
                }
            }
            item("home_navigation") {
                var browseMenu by remember { mutableStateOf(false) }
                var libraryMenu by remember { mutableStateOf(false) }
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically
                ) {
                    Box {
                        TextButton(onClick = { browseMenu = true }, contentPadding = PaddingValues(horizontal = 4.dp)) {
                            Text(type.title, color = accent, fontWeight = FontWeight.SemiBold)
                            Icon(Icons.Rounded.ExpandMore, null, tint = accent, modifier = Modifier.size(18.dp))
                        }
                        YangDropdownMenu(expanded = browseMenu, onDismissRequest = { browseMenu = false }) {
                            HomeType.entries.forEach { destination ->
                                DropdownMenuItem(
                                    text = { Text(destination.title, color = if (destination == type) accent else TextWhite) },
                                    trailingIcon = if (destination == type) {
                                        { Icon(Icons.Rounded.Check, "Seleccionado", tint = accent, modifier = Modifier.size(18.dp)) }
                                    } else null,
                                    onClick = { browseMenu = false; type = destination }
                                )
                            }
                        }
                    }
                    Box {
                        TextButton(onClick = { libraryMenu = true }, contentPadding = PaddingValues(horizontal = 4.dp)) {
                            Text("Biblioteca", color = TextWhite.copy(alpha = .77f))
                            Icon(Icons.Rounded.ExpandMore, null, tint = TextWhite.copy(alpha = .70f), modifier = Modifier.size(18.dp))
                        }
                        YangDropdownMenu(expanded = libraryMenu, onDismissRequest = { libraryMenu = false }) {
                            listOf(HomePage.HISTORY, HomePage.LATER, HomePage.PLAYLISTS).forEach { destination ->
                                DropdownMenuItem(
                                    text = { Text(destination.title, color = TextWhite) },
                                    onClick = {
                                        libraryMenu = false
                                        if (destination == HomePage.PLAYLISTS && !account.connected) onAccount() else page = destination
                                    }
                                )
                            }
                        }
                    }
                }
            }
            if (type == HomeType.FOR_YOU || type == HomeType.VIDEOS) {
                if (videoSeed != null && videoPicks.any(preferences::allows)) {
                    item("video_picks") {
                        YouTubeSectionTitle("Porque viste…", subtitle = videoSeed.title)
                        YouTubeCards(videoPicks.filter(preferences::allows).take(8), onPlay, recommendationMenu)
                    }
                }
            }
            if ((type == HomeType.FOR_YOU || type == HomeType.MUSIC) && musicSeed != null && musicPicks.any(preferences::allows)) {
                item("music_picks_title") { YouTubeSectionTitle("Porque escuchaste…", subtitle = musicSeed.title) }
                youtubeSongList(musicPicks.filter(preferences::allows).take(4), onPlay, recommendationMenu, "because_music")
            }
            if (type == HomeType.FOLLOWING || (type == HomeType.FOR_YOU && visibleUploads.isNotEmpty())) {
                item("following") {
                    YouTubeSectionTitle("Novedades de tus canales", "Ver todo", onAction = { page = HomePage.UPLOADS }.takeIf { visibleUploads.isNotEmpty() })
                    if (preferences.following.isNotEmpty()) {
                        LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            items(preferences.following, key = { it.url }) { channel ->
                                Column(Modifier.width(76.dp).clip(RoundedCornerShape(12.dp)).clickable { online.openChannel(channel) }.padding(4.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally) {
                                    AsyncImage(channel.image, null, Modifier.size(46.dp).clip(CircleShape).background(SurfaceCard), contentScale = ContentScale.Crop)
                                    Text(channel.name, color = TextMuted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
                when {
                    preferences.following.isEmpty() -> item { HomeMessage("Abre un canal desde un video o la búsqueda y toca Seguir.", "Buscar canales") {
                        online.selectSearchType(YouTubeSearchType.CHANNELS)
                        onSearch(null)
                    } }
                    uploadsError -> item { HomeMessage("No se pudieron actualizar los canales.", "Reintentar", reload) }
                    visibleUploads.isEmpty() && !uploadsBusy -> item { HomeMessage("Aún no hay videos de los canales que sigues.") }
                    else -> youtubeSongList(visibleUploads.take(if (type == HomeType.FOLLOWING) 24 else 3), onPlay, recommendationMenu, "uploads")
                }
            }
            if (type != HomeType.FOLLOWING) {
                val suggestions = discovery.filter { preferences.allows(it) && it.id !in recentlyPlayed }
                if (suggestions.isNotEmpty()) {
                    item("discover") {
                        YouTubeSectionTitle(if (type == HomeType.VIDEOS) "Para ver" else "Para escuchar")
                        YouTubeCards(suggestions.take(12), onPlay, recommendationMenu)
                    }
                }
                if (discoveryError && discovery.isEmpty() && state.shelves.isEmpty()) {
                    item("discover_error") { HomeMessage("No se pudieron cargar las sugerencias.", "Reintentar", reload) }
                }
            }
            if (type == HomeType.FOR_YOU || type == HomeType.MUSIC) {
                state.shelves.forEachIndexed { index, shelf ->
                    val songs = shelf.songs.filter(preferences::allows)
                    if (songs.isNotEmpty() || shelf.playlists.isNotEmpty()) {
                        item("shelf_$index") {
                            YouTubeSectionTitle(shelf.title)
                            if (songs.isNotEmpty()) YouTubeCards(songs.take(12), onPlay, recommendationMenu)
                            if (shelf.playlists.isNotEmpty()) YouTubePlaylistCards(shelf.playlists.take(10), onPlaylist)
                        }
                    }
                }
                if (state.playlists.isNotEmpty()) item("playlists") {
                    YouTubeSectionTitle("Tus playlists", "Ver todas") { page = HomePage.PLAYLISTS }
                    YouTubePlaylistCards(state.playlists.take(8), onPlaylist)
                }
                if (state.homeError != null && state.shelves.isEmpty()) {
                    item("home_error") { HomeMessage(state.homeError.orEmpty(), "Reintentar", reload) }
                }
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
                value = if (music) online.recommendSearchQueue(seed) else online.relatedVideos(seed)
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
private fun YouTubeCards(songs: List<Song>, onPlay: (Song) -> Unit, actions: @Composable (Song) -> Unit) {
    LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        items(songs.distinctBy(Song::id), key = { it.id }) { song ->
            YouTubeCard(song, Modifier.width(176.dp), song.artist, { onPlay(song) }) { actions(song) }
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
            Column(Modifier.width(106.dp).clip(RoundedCornerShape(12.dp)).clickable { onPlaylist(playlist) }) {
                AsyncImage(playlist.image, null, Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(12.dp))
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
