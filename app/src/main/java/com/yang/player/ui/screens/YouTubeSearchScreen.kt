package com.yang.player.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yang.player.model.Song
import com.yang.player.online.*
import com.yang.player.ui.components.*
import com.yang.player.ui.theme.*
import kotlinx.coroutines.CancellationException

@Composable
internal fun YouTubeSearchScreen(
    online: OnlineCoordinator,
    favorites: List<Song>,
    currentSongId: String?,
    playing: Boolean,
    requestFocus: Boolean,
    onFocusHandled: () -> Unit,
    sourceSelector: @Composable () -> Unit,
    onPlay: (Song) -> Unit,
    onPlaylistSong: (Song, List<Song>) -> Unit,
    onNext: (Song) -> Unit,
    onQueue: (Song) -> Unit,
    onFavorite: (Song) -> Unit,
    onDownload: (Song) -> Unit,
    onAudioSettings: () -> Unit,
    playbackError: String?,
    onRetryPlayback: () -> Unit
) {
    val state by online.state.collectAsState()
    val preferences by online.preferences.collectAsState()
    val accent = LocalArtworkAccent.current
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val list = rememberLazyListState()
    var focused by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var groupVersions by rememberSaveable { mutableStateOf(true) }
    var expanded by remember(state.resultTitle, state.searchType) { mutableStateOf(emptySet<String>()) }
    var options by remember { mutableStateOf<Song?>(null) }
    var discovery by remember { mutableStateOf(emptyList<Song>()) }
    var discoveryError by remember { mutableStateOf(false) }
    val idle = !state.showingResults && state.query.isBlank()
    val groups = remember(state.results, state.searchType, state.activePlaylist, groupVersions) {
        if (groupVersions && state.searchType == YouTubeSearchType.SONGS && state.activePlaylist == null)
            YouTubeSearchQueue.versionGroups(state.results)
        else state.results.map { listOf(it) }
    }
    val suggestionsVisible = focused && state.suggestions.isNotEmpty()
    fun submit(query: String) {
        online.search(query)
        focusManager.clearFocus()
        keyboard?.hide()
    }
    LaunchedEffect(requestFocus) {
        if (requestFocus) {
            focus.requestFocus()
            keyboard?.show()
            onFocusHandled()
        }
    }
    LaunchedEffect(state.resultTitle, state.searchType) { list.scrollToItem(0) }
    LaunchedEffect(idle, focused, state.searchType) {
        if (!idle || focused) return@LaunchedEffect
        discoveryError = false
        try {
            discovery = online.discover(if (state.searchType == YouTubeSearchType.SONGS) YouTubeDiscovery.MUSIC else YouTubeDiscovery.VIDEOS, false)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { discoveryError = true }
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text("Buscar", color = TextWhite, fontSize = 28.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            IconButton(onClick = onAudioSettings) { Icon(Icons.Rounded.Tune, "Ajustes de audio", tint = TextMuted) }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, "Opciones de búsqueda", tint = TextMuted) }
                YangDropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text("Agrupar versiones", color = TextWhite) },
                        trailingIcon = { if (groupVersions) Icon(Icons.Rounded.Check, null, tint = accent) },
                        onClick = { groupVersions = !groupVersions; menu = false }
                    )
                }
            }
        }
        sourceSelector()
        OutlinedTextField(
            value = state.query, onValueChange = online::changeQuery, singleLine = true,
            placeholder = { Text("Canción, artista o enlace", color = TextMuted, fontSize = 15.sp) },
            leadingIcon = {
                IconButton(onClick = { if (state.activePlaylist != null) online.clearSearch() else submit(state.query) }) {
                    Icon(if (state.activePlaylist != null) Icons.AutoMirrored.Rounded.ArrowBack else Icons.Rounded.Search,
                        if (state.activePlaylist != null) "Volver a buscar" else "Buscar en YouTube", tint = accent)
                }
            },
            trailingIcon = {
                if (state.query.isNotEmpty()) IconButton(onClick = { online.clearSearch(); focus.requestFocus() }) {
                    Icon(Icons.Rounded.Close, "Limpiar búsqueda", tint = TextMuted)
                }
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { submit(state.query) }),
            shape = RoundedCornerShape(22.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = TextWhite, unfocusedTextColor = TextWhite, cursorColor = accent,
                focusedBorderColor = accent.copy(alpha = .4f), unfocusedBorderColor = TextWhite.copy(alpha = .08f),
                focusedContainerColor = TextWhite.copy(alpha = .055f), unfocusedContainerColor = TextWhite.copy(alpha = .055f)
            ),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)
                .focusRequester(focus).onFocusChanged {
                    if (it.isFocused && !focused) online.changeQuery(state.query)
                    focused = it.isFocused
                }
        )
        if (state.activePlaylist == null) YouTubeTabs(YouTubeSearchType.entries, state.searchType, YouTubeSearchType::label) {
            focusManager.clearFocus()
            keyboard?.hide()
            online.selectSearchType(it)
        }
        Box(Modifier.fillMaxWidth().height(6.dp).padding(top = 3.dp)) {
            if (state.searching) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), color = accent, trackColor = accent.copy(alpha = .08f))
        }
        LazyColumn(
            state = list, modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(start = 8.dp, end = 8.dp, top = 6.dp, bottom = 185.dp)
        ) {
            if (suggestionsVisible) {
                items(state.suggestions, key = { "suggest:$it" }) { suggestion ->
                    ListItem(
                        headlineContent = { Text(suggestion, color = TextWhite) },
                        leadingContent = { Icon(Icons.Rounded.Search, null, tint = TextMuted) },
                        trailingContent = { IconButton(onClick = { online.changeQuery(suggestion); focus.requestFocus() }) {
                            Icon(Icons.Rounded.NorthWest, "Usar sugerencia", tint = TextMuted)
                        } },
                        colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                        modifier = Modifier.fillMaxWidth().clickable { submit(suggestion) }
                    )
                }
            } else {
                state.activePlaylist?.let { playlist -> item("playlistTitle") {
                    Text(playlist.title, color = TextWhite, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(12.dp))
                } }
                if (state.correctedQuery.isNotBlank()) item("corrected") {
                    Text("Resultados para «${state.correctedQuery}»", color = TextMuted, modifier = Modifier.padding(12.dp))
                }
                if (playbackError != null) item("playbackError") {
                    Text(playbackError, color = TextMuted, modifier = Modifier.padding(horizontal = 12.dp))
                    Row {
                        TextButton(onClick = onRetryPlayback) { Text("Reintentar", color = accent) }
                        val track = online.knownTracks.value.firstOrNull { it.id == currentSongId }
                        if (track != null) TextButton(onClick = { submit(track.title) }) {
                            Text("Buscar otra versión", color = accent)
                        }
                    }
                }
                if (state.searchError != null) item("searchError") {
                    Text(state.searchError.orEmpty(), color = TextMuted, modifier = Modifier.padding(horizontal = 12.dp))
                    TextButton(onClick = online::retrySearch) { Text("Reintentar búsqueda", color = accent) }
                }
                items(state.resultChannels, key = { "channel:${it.url}" }) { channel ->
                    YouTubeBrowseRow(channel.name, "Canal", channel.image, { online.openChannel(channel) }, Modifier.padding(horizontal = 12.dp).animateItem(), circle = true)
                }
                items(state.resultPlaylists, key = { "playlist:${it.id}" }) { playlist ->
                    YouTubeBrowseRow(playlist.title, playlist.subtitle, playlist.image, { online.openPlaylist(playlist) }, Modifier.padding(horizontal = 12.dp).animateItem())
                }
                items(groups.withIndex().toList(), key = { "${it.index}:${it.value.first().id}" }, contentType = { "song" }) { indexed ->
                    val group = indexed.value
                    val song = group.first()
                    SongListItem(song, song.id == currentSongId, {
                        if (state.activePlaylist == null) onPlay(song) else onPlaylistSong(song, state.results)
                    }, Modifier.animateItem().fillMaxWidth().padding(vertical = 3.dp),
                        onOptionsClick = { options = song }, isPlaybackActive = playing)
                    if (group.size > 1) {
                        TextButton(onClick = { expanded = if (song.id in expanded) expanded - song.id else expanded + song.id },
                            modifier = Modifier.padding(start = 60.dp)) {
                            Text(if (song.id in expanded) "Ocultar versiones" else "Ver ${group.size - 1} versiones", color = accent)
                        }
                        if (song.id in expanded) group.drop(1).forEach { version ->
                            SongListItem(version, version.id == currentSongId, { onPlay(version) },
                                Modifier.fillMaxWidth().padding(start = 20.dp), onOptionsClick = { options = version }, isPlaybackActive = playing)
                        }
                    }
                }
                if (idle) {
                    items(discovery.filter(preferences::allows), key = { "discover:${it.id}" }, contentType = { "song" }) { song ->
                        SongListItem(song, song.id == currentSongId, { onPlay(song) },
                            Modifier.fillMaxWidth().padding(vertical = 3.dp), onOptionsClick = { options = song }, isPlaybackActive = playing)
                    }
                    if (discoveryError) item { Text("Busca una canción o un artista para empezar.", color = TextMuted, modifier = Modifier.padding(16.dp)) }
                }
                if (state.showingResults && !state.searching && groups.isEmpty() && state.resultChannels.isEmpty() &&
                    state.resultPlaylists.isEmpty() && state.searchError == null) item("empty") {
                    Text("No se encontraron resultados", color = TextMuted, modifier = Modifier.padding(16.dp))
                }
                if (state.hasMoreResults) item("more") {
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        TextButton(onClick = online::searchMore, enabled = !state.loadingMore) {
                            Text(if (state.loadingMore) "Cargando…" else if (state.moreError != null) "Reintentar" else "Cargar más", color = accent)
                        }
                    }
                }
            }
        }
    }
    options?.let { song ->
        SongOptionsMenuModal(song, favorites.any { it.id == song.id }, { options = null },
            onNext, onQueue, onFavorite, onViewArtist = { online.openChannel(song) },
            onDownload = { onDownload(song) }, watchLater = preferences.watchLater.any { it.id == song.id },
            onWatchLater = online::toggleWatchLater)
    }
}
