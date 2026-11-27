package com.yang.player.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.yang.player.model.Song
import com.yang.player.online.OnlineCoordinator
import com.yang.player.online.OnlinePlaylist
import com.yang.player.online.YouTubeChannelPage
import com.yang.player.ui.theme.LocalArtworkAccent
import com.yang.player.ui.theme.LocalOverlaySurface
import com.yang.player.ui.theme.SurfaceCard
import com.yang.player.ui.theme.TextMuted
import com.yang.player.ui.theme.TextWhite

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun YouTubeChannelSheet(
    page: YouTubeChannelPage,
    online: OnlineCoordinator,
    onPlay: (Song) -> Unit,
    onPlaylist: (OnlinePlaylist) -> Unit
) {
    val preferences by online.preferences.collectAsState()
    val accent = LocalArtworkAccent.current
    val follows = preferences.following.any { it.url == page.channel.url }
    var showPlaylists by rememberSaveable { mutableStateOf(false) }
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = online::closeChannel,
        sheetState = sheet,
        containerColor = LocalOverlaySurface.current,
        contentColor = TextWhite
    ) {
        LazyColumn(
            Modifier.fillMaxWidth().fillMaxHeight(.85f),
            contentPadding = PaddingValues(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item("channel_header") {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    AsyncImage(page.channel.image, null, Modifier.size(60.dp).clip(CircleShape).background(SurfaceCard), contentScale = ContentScale.Crop)
                    Column(Modifier.weight(1f)) {
                        Text(page.channel.name.ifBlank { "Canal de YouTube" }, color = TextWhite, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    }
                    if (page.channel.url.isNotBlank() && !page.loading) {
                        FilledTonalButton(
                            onClick = { online.toggleFollowing(page.channel) },
                            colors = ButtonDefaults.filledTonalButtonColors(containerColor = accent.copy(alpha = .17f), contentColor = accent)
                        ) { Text(if (follows) "Siguiendo" else "Seguir") }
                    }
                }
            }
            item("channel_tabs") {
                YouTubeTabs(listOf(false, true), showPlaylists, { if (it) "Playlists" else "Videos" }) { showPlaylists = it }
            }
            if (showPlaylists) {
                items(page.playlists, key = { it.id }) { playlist ->
                    YouTubeBrowseRow(playlist.title, playlist.subtitle, playlist.image, { onPlaylist(playlist) }, Modifier.padding(horizontal = 20.dp))
                }
            } else {
                items(page.videos, key = { it.id }) { song ->
                    YouTubeBrowseRow(song.title, song.artist, song.artworkUri, { onPlay(song) }, Modifier.padding(horizontal = 20.dp), song = song) {
                        YouTubeItemMenu(song, preferences.watchLater.any { it.id == song.id }, online::toggleWatchLater)
                    }
                }
            }
            item("channel_status") {
                val hasMore = if (showPlaylists) page.hasMorePlaylists else page.hasMoreVideos
                val empty = if (showPlaylists) page.playlists.isEmpty() else page.videos.isEmpty()
                Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    when {
                        page.loading || page.loadingMore -> CircularProgressIndicator(Modifier.size(24.dp), color = accent)
                        page.error != null -> {
                            Text(page.error, color = TextMuted)
                            TextButton(onClick = { if (hasMore) online.loadMoreChannel(showPlaylists) else online.retryChannel() }) {
                                Text("Reintentar", color = accent)
                            }
                        }
                        hasMore -> TextButton(onClick = { online.loadMoreChannel(showPlaylists) }) { Text("Cargar más", color = accent) }
                        empty -> Text(if (showPlaylists) "Este canal no tiene playlists visibles." else "Este canal no tiene videos visibles.", color = TextMuted)
                    }
                }
            }
        }
    }
}
