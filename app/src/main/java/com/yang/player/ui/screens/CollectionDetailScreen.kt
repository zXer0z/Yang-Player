package com.yang.player.ui.screens

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.yang.player.data.OfficialAlbumTrack
import com.yang.player.data.rememberArtistPhoto
import com.yang.player.data.rememberMissingTracks
import com.yang.player.model.Song
import com.yang.player.ui.components.SongListItem
import com.yang.player.ui.components.SongOptionsMenuModal
import com.yang.player.ui.theme.BackgroundDark
import com.yang.player.ui.theme.LocalArtworkAccent
import com.yang.player.ui.theme.rememberArtworkPalette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun CollectionDetailScreen(
    title: String, isArtist: Boolean, tracks: List<Song>, favoriteIds: Set<String>, currentSongId: String?, isPlaying: Boolean,
    bottomContentPadding: Dp, onBack: () -> Unit, onPlay: (Song, List<Song>) -> Unit,
    onPlayNext: (Song) -> Unit, onAddToQueue: (Song) -> Unit, onFavorite: (Song) -> Unit, onAddCollection: (List<Song>) -> Unit,
    onStartRadio: ((Song) -> Unit)? = null,
    cloudPlaylists: List<com.yang.player.data.CloudPlaylistSummary> = emptyList(),
    onCreateCloudPlaylist: ((String, List<Song>) -> Unit)? = null,
    onAddToCloudPlaylist: ((String, List<Song>) -> Unit)? = null,
    onSearchMissingTrack: (suspend (title: String, artist: String, album: String, durationMs: Long) -> Song?)? = null,
    onPlayOnline: ((Song) -> Unit)? = null,
    onDownloadOnline: ((Song) -> Unit)? = null,
) {
    key(title, isArtist) {
        val cover = tracks.firstOrNull { it.artworkUri != null } ?: tracks.firstOrNull()
        val artistPhoto = rememberArtistPhoto(if (isArtist) title else null)
        val effectiveCoverUri = if (isArtist && !artistPhoto.isNullOrBlank()) artistPhoto else cover?.artworkUri
        val palette = rememberArtworkPalette(effectiveCoverUri, cover)
        val body = lerp(BackgroundDark, palette.midColor, 0.40f)
        val menuBg = lerp(BackgroundDark, palette.accentColor, 0.14f)
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        var options by remember { mutableStateOf<Song?>(null) }
        var loadingMissingId by remember { mutableStateOf<Long?>(null) }
        val minutes = remember(tracks) { tracks.sumOf { it.durationMs } / 60_000 }
        val albumCredit = remember(tracks) { com.yang.player.data.LibraryGrouping(tracks).let { groups -> tracks.firstOrNull()?.let(groups::albumCredit).orEmpty() } }
        val missingTracks by rememberMissingTracks(if (!isArtist) title else "", if (!isArtist) albumCredit else "", tracks)

        fun resolveAndRunMissing(missing: OfficialAlbumTrack, forDownload: Boolean) {
            if (loadingMissingId != null) return
            val searcher = onSearchMissingTrack
            if (searcher == null) {
                Toast.makeText(context, "Búsqueda online no disponible.", Toast.LENGTH_SHORT).show()
                return
            }
            loadingMissingId = missing.id
            scope.launch {
                try {
                    val found = searcher(missing.title, missing.artist.ifBlank { albumCredit }, title, missing.durationSec * 1000L)
                    if (found != null) {
                        val enriched = found.copy(artworkUri = cover?.artworkUri ?: found.artworkUri)
                        if (forDownload) {
                            onDownloadOnline?.invoke(enriched)
                        } else {
                            onPlayOnline?.invoke(enriched)
                        }
                    } else if (!forDownload && !missing.previewUrl.isNullOrBlank()) {
                        val previewSong = Song(
                            id = "preview_${missing.id}",
                            title = missing.title,
                            artist = missing.artist,
                            album = title,
                            durationMs = missing.durationSec * 1000L,
                            mediaUri = missing.previewUrl,
                            artworkUri = cover?.artworkUri,
                            format = com.yang.player.model.AudioFormat.MP3
                        )
                        Toast.makeText(context, "Sin resultado en YouTube · reproduciendo muestra (30s)", Toast.LENGTH_SHORT).show()
                        onPlay(previewSong, listOf(previewSong))
                    } else {
                        Toast.makeText(context, "No se encontró «${missing.title}» en YouTube.", Toast.LENGTH_SHORT).show()
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    Toast.makeText(context, "Error al buscar «${missing.title}» en YouTube.", Toast.LENGTH_SHORT).show()
                } finally {
                    loadingMissingId = null
                }
            }
        }

        val listState = rememberLazyListState()
        val showCollapsedBar by remember {
            derivedStateOf { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 380 }
        }
        CompositionLocalProvider(LocalArtworkAccent provides palette.accentColor) {
            Box(Modifier.fillMaxSize().background(body)) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    state = listState,
                    contentPadding = PaddingValues(bottom = bottomContentPadding)
                ) {
                    item {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .aspectRatio(1f)
                                .graphicsLayer {
                                    val offset = if (listState.firstVisibleItemIndex == 0) listState.firstVisibleItemScrollOffset.toFloat() else 1000f
                                    translationY = offset * 0.34f
                                    alpha = (1f - (offset / 760f)).coerceIn(0.25f, 1f)
                                }
                        ) {
                            Icon(
                                if (isArtist) Icons.Rounded.Person else Icons.Rounded.Album,
                                null,
                                tint = palette.accentColor.copy(alpha = 0.2f),
                                modifier = Modifier.align(Alignment.Center).size(100.dp)
                            )
                            AsyncImage(effectiveCoverUri, title, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                            Box(Modifier.fillMaxWidth().height(WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 48.dp).background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = .45f), Color.Transparent))))
                            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Transparent, 0.50f to Color.Transparent, 1f to body)))
                        }
                        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(title, color = Color.White, fontSize = 27.sp, fontWeight = FontWeight.Bold, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                            if (!isArtist) Text(albumCredit, color = Color.White.copy(alpha = 0.65f), fontSize = 17.sp, modifier = Modifier.padding(top = 12.dp))
                            val completionText = if (!isArtist && missingTracks.isNotEmpty()) " · ${tracks.size} de ${tracks.size + missingTracks.size} canciones" else " · $minutes min"
                            Text("${tracks.size} ${if (tracks.size == 1) "canción" else "canciones"}$completionText", color = Color.White.copy(alpha = 0.45f), fontSize = 13.sp, modifier = Modifier.padding(top = 12.dp))
                            Row(Modifier.fillMaxWidth().padding(top = 26.dp, bottom = 24.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                                FilledIconButton(onClick = { val shuffled = tracks.shuffled(); shuffled.firstOrNull()?.let { onPlay(it, shuffled) } }, enabled = tracks.isNotEmpty(),
                                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = Color.White.copy(alpha = 0.07f), contentColor = palette.accentColor), modifier = Modifier.size(50.dp)) {
                                    Icon(Icons.Rounded.Shuffle, "Reproducir aleatoriamente")
                                }
                                Button(onClick = { tracks.firstOrNull()?.let { onPlay(it, tracks) } }, enabled = tracks.isNotEmpty(), modifier = Modifier.weight(1f).height(50.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = palette.accentColor, contentColor = BackgroundDark)) {
                                    Icon(Icons.Rounded.PlayArrow, null)
                                    Text("Reproducir", fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 6.dp))
                                }
                                FilledIconButton(onClick = { onAddCollection(tracks); Toast.makeText(context, "${tracks.size} canciones añadidas a la cola", Toast.LENGTH_SHORT).show() }, enabled = tracks.isNotEmpty(),
                                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = Color.White.copy(alpha = 0.07f), contentColor = palette.accentColor), modifier = Modifier.size(50.dp)) {
                                    Icon(Icons.Rounded.Add, "Añadir a la cola")
                                }
                            }
                        }
                    }
                    item(key = "wikipedia") {
                        com.yang.player.ui.components.WikipediaCard(title, albumCredit, isArtist)
                    }
                    items(tracks, key = { it.id }) { song ->
                        SongListItem(song, song.id == currentSongId, onClick = { onPlay(song, tracks) }, onOptionsClick = { options = song }, isPlaybackActive = isPlaying)
                    }
                    if (!isArtist && missingTracks.isNotEmpty()) {
                        item(key = "missing_section_header") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 24.dp, end = 24.dp, top = 28.dp, bottom = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Faltantes",
                                    color = Color.White.copy(alpha = 0.55f),
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = "${missingTracks.size} canciones faltantes",
                                    color = palette.accentColor.copy(alpha = 0.85f),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }
                        items(missingTracks, key = { "missing_${it.id}_${it.position}" }) { missing ->
                            MissingTrackRow(
                                track = missing,
                                coverUri = cover?.artworkUri,
                                accentColor = palette.accentColor,
                                menuBg = menuBg,
                                isLoading = loadingMissingId == missing.id,
                                enabled = loadingMissingId == null,
                                onPlayOnline = { resolveAndRunMissing(missing, forDownload = false) },
                                onDownloadOnline = { resolveAndRunMissing(missing, forDownload = true) }
                            )
                        }
                    }
                }
                // Collapsing translucent editorial top bar
                AnimatedVisibility(
                    visible = showCollapsedBar,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(body.copy(alpha = 0.90f))
                            .border(
                                width = 0.5.dp,
                                color = Color.White.copy(alpha = 0.08f)
                            )
                            .statusBarsPadding()
                            .padding(start = 72.dp, end = 16.dp, top = 12.dp, bottom = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = title,
                            color = Color.White,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (tracks.isNotEmpty()) {
                            FilledIconButton(
                                onClick = { tracks.firstOrNull()?.let { onPlay(it, tracks) } },
                                colors = IconButtonDefaults.filledIconButtonColors(
                                    containerColor = palette.accentColor,
                                    contentColor = BackgroundDark
                                ),
                                modifier = Modifier.size(38.dp)
                            ) {
                                Icon(Icons.Rounded.PlayArrow, "Reproducir", modifier = Modifier.size(22.dp))
                            }
                        }
                    }
                }
                // Drawn after the list and header bar so back navigation is always accessible.
                IconButton(onClick = onBack, modifier = Modifier.align(Alignment.TopStart).statusBarsPadding().padding(horizontal = 14.dp, vertical = 10.dp)
                    .size(44.dp).clip(CircleShape).background(Color.Black.copy(alpha = if (showCollapsedBar) 0.25f else 0.45f))) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Volver", tint = Color.White)
                }
            }
            options?.let { song -> SongOptionsMenuModal(song, song.id in favoriteIds, onDismiss = { options = null },
                onPlayNext = onPlayNext, onAddToQueue = onAddToQueue, onToggleFavorite = onFavorite,
                onStartRadio = onStartRadio, cloudPlaylists = cloudPlaylists,
                onCreateCloudPlaylist = onCreateCloudPlaylist, onAddToCloudPlaylist = onAddToCloudPlaylist) }
        }
    }
}

@Composable
private fun MissingTrackRow(
    track: OfficialAlbumTrack,
    coverUri: String?,
    accentColor: Color,
    menuBg: Color,
    isLoading: Boolean,
    enabled: Boolean,
    onPlayOnline: () -> Unit,
    onDownloadOnline: () -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val durationStr = remember(track.durationSec) {
        val m = track.durationSec / 60
        val s = track.durationSec % 60
        "%d:%02d".format(m, s)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onPlayOnline)
            .padding(start = 24.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(46.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(Color.White.copy(alpha = 0.05f)),
            contentAlignment = Alignment.Center
        ) {
            if (coverUri != null) {
                AsyncImage(
                    model = coverUri,
                    contentDescription = null,
                    modifier = Modifier
                        .fillMaxSize()
                        .alpha(0.42f),
                    contentScale = ContentScale.Crop
                )
            } else {
                Icon(
                    Icons.Rounded.Album,
                    null,
                    tint = Color.White.copy(alpha = 0.22f),
                    modifier = Modifier.size(22.dp)
                )
            }
            if (isLoading) {
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        color = accentColor,
                        trackColor = accentColor.copy(alpha = 0.25f),
                        strokeWidth = 2.dp
                    )
                }
            }
        }

        Spacer(Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = track.title,
                color = Color.White.copy(alpha = 0.54f),
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = if (isLoading) "Buscando en YouTube…" else track.artist,
                color = if (isLoading) accentColor.copy(alpha = 0.85f) else Color.White.copy(alpha = 0.34f),
                fontSize = 12.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Spacer(Modifier.width(8.dp))

        Text(
            text = durationStr,
            color = Color.White.copy(alpha = 0.32f),
            fontSize = 12.sp
        )

        Box {
            IconButton(
                onClick = { menuExpanded = true },
                enabled = enabled,
                modifier = Modifier.size(40.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.MoreHoriz,
                    contentDescription = "Opciones de ${track.title}",
                    tint = Color.White.copy(alpha = 0.42f),
                    modifier = Modifier.size(22.dp)
                )
            }
            DropdownMenu(
                expanded = menuExpanded,
                onDismissRequest = { menuExpanded = false },
                containerColor = menuBg
            ) {
                DropdownMenuItem(
                    leadingIcon = { Icon(Icons.Rounded.PlayArrow, null, tint = accentColor, modifier = Modifier.size(20.dp)) },
                    text = { Text("Reproducir", color = Color.White) },
                    onClick = {
                        menuExpanded = false
                        onPlayOnline()
                    }
                )
                DropdownMenuItem(
                    leadingIcon = { Icon(Icons.Rounded.Download, null, tint = accentColor, modifier = Modifier.size(20.dp)) },
                    text = { Text("Descargar", color = Color.White) },
                    onClick = {
                        menuExpanded = false
                        onDownloadOnline()
                    }
                )
            }
        }
    }
}
