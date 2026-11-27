package com.yang.player.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.util.UnstableApi
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.size.Precision
import com.yang.player.data.OnlineMetadata
import com.yang.player.data.sameSongFile
import com.yang.player.model.Song
import com.yang.player.online.DownloadedMedia
import com.yang.player.online.YouTubeDownloads
import com.yang.player.ui.components.MetadataCompletionSheet
import com.yang.player.ui.components.NowPlayingIndicator
import com.yang.player.ui.theme.BackgroundDark
import com.yang.player.ui.theme.LocalArtworkAccent
import com.yang.player.ui.theme.SurfaceCard
import com.yang.player.ui.theme.TextMuted
import com.yang.player.ui.theme.TextWhite
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@UnstableApi
@Composable
internal fun DownloadsScreen(
    bottomPadding: Dp,
    currentSong: Song?,
    isPlaying: Boolean,
    onPlayAudio: (Uri) -> Unit,
    onDeletedAudio: (Song) -> Unit,
    sourceSelector: @Composable () -> Unit
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val downloads = remember(context) { YouTubeDownloads.get(context) }
    val onlineMetadata = remember(context) { OnlineMetadata.get(context) }
    val metadataRevision by onlineMetadata.changes.collectAsState()
    val history by downloads.history.collectAsState()
    val status by downloads.status.collectAsState()
    val accent = LocalArtworkAccent.current
    val panel = lerp(BackgroundDark, accent, .12f)
    val scope = rememberCoroutineScope()
    var message by remember { mutableStateOf<String?>(null) }
    var activeMenu by remember { mutableStateOf<Uri?>(null) }
    var confirming by remember { mutableStateOf<DownloadedMedia?>(null) }
    var editing by remember { mutableStateOf<Pair<DownloadedMedia, Song>?>(null) }
    var busy by remember { mutableStateOf(false) }

    // Load full audio metadata (artwork, artist, title, duration) for each downloaded audio item
    var resolvedSongs by remember { mutableStateOf<Map<Uri, Song>>(emptyMap()) }
    LaunchedEffect(history, metadataRevision) {
        val loaded = withContext(Dispatchers.IO) {
            buildMap {
                for (file in history) {
                    if (!file.mimeType.startsWith("video/")) {
                        runCatching { downloads.openDownloadedAudio(file) }.getOrNull()?.let { put(file.uri, it) }
                    }
                }
            }
        }
        resolvedSongs = loaded
    }

    Column(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "Descargadas",
                    color = TextWhite,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                if (history.isNotEmpty()) {
                    Text(
                        text = "${history.size}",
                        color = TextMuted,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            sourceSelector()
        }
        LazyColumn(
            contentPadding = PaddingValues(bottom = bottomPadding),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            status?.takeIf { it.running }?.let { active ->
                item {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 6.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(accent.copy(alpha = .11f))
                            .border(1.dp, accent.copy(alpha = .26f), RoundedCornerShape(16.dp))
                            .padding(14.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = active.title,
                                color = TextWhite,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            active.progress?.let { pct ->
                                Spacer(Modifier.width(8.dp))
                                Text("$pct%", color = accent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                        Spacer(Modifier.height(2.dp))
                        Text(active.stage, color = accent, style = MaterialTheme.typography.labelMedium)
                        val progress = active.progress
                        Spacer(Modifier.height(10.dp))
                        if (progress == null) {
                            LinearProgressIndicator(
                                modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                                color = accent,
                                trackColor = Color.White.copy(alpha = .12f)
                            )
                        } else {
                            LinearProgressIndicator(
                                progress = { progress / 100f },
                                modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                                color = accent,
                                trackColor = Color.White.copy(alpha = .12f)
                            )
                        }
                        TextButton(
                            onClick = downloads::cancel,
                            contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp)
                        ) { Text("Cancelar", color = accent) }
                    }
                }
            }
            message?.let {
                item {
                    Text(it, color = accent, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
                }
            }
            if (history.isEmpty() && status?.running != true) {
                item {
                    Text(
                        text = "Todavía no hay archivos descargados.",
                        color = TextMuted,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 24.dp)
                    )
                }
            }
            items(history, key = { it.uri.toString() }) { file ->
                val video = file.mimeType.startsWith("video/")
                val song = resolvedSongs[file.uri]
                val displayTitle = song?.title?.takeIf { it.isNotBlank() } ?: file.title
                val displaySubtitle = when {
                    video -> "Video"
                    song != null -> {
                        val artist = song.artist.takeUnless(OnlineMetadata::missing) ?: "Artista desconocido"
                        val album = song.album.takeUnless(OnlineMetadata::missing)
                        if (album != null) "$artist · $album" else artist
                    }
                    else -> "Audio"
                }
                val durationLabel = song?.durationMs?.takeIf { it > 0L }?.let(::formatDownloadDuration)
                val isCurrent = !video && currentSong != null && song != null && sameSongFile(currentSong, song)

                val imageRequest = remember(song?.id, song?.artworkUri, song?.mediaUri, metadataRevision) {
                    song?.let {
                        ImageRequest.Builder(context)
                            .data(it.artworkUri ?: it.mediaUri)
                            .size(150, 150)
                            .precision(Precision.INEXACT)
                            .crossfade(false)
                            .build()
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 3.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            message = null
                            if (!video) onPlayAudio(file.uri)
                            else try {
                                context.startActivity(
                                    Intent(Intent.ACTION_VIEW)
                                        .setDataAndType(file.uri, file.mimeType)
                                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                )
                            } catch (_: Exception) {
                                message = "No se pudo abrir el video. Comprueba el archivo y su carpeta."
                            }
                        }
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Artwork thumbnail (matches SongListItem)
                    Box(
                        modifier = Modifier
                            .size(46.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(SurfaceCard),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (video) Icons.Rounded.Videocam else Icons.Rounded.MusicNote,
                            contentDescription = null,
                            tint = if (video) accent.copy(alpha = .75f) else Color.White.copy(alpha = 0.18f),
                            modifier = Modifier.size(22.dp)
                        )
                        if (imageRequest != null) {
                            AsyncImage(
                                model = imageRequest,
                                contentDescription = displayTitle,
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop
                            )
                        }
                        if (isCurrent) {
                            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.52f)))
                            NowPlayingIndicator(
                                isPlaying = isPlaying,
                                color = accent,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                    }

                    Spacer(Modifier.width(12.dp))

                    // Title + Artist/Album
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = displayTitle,
                            color = if (isCurrent) accent else TextWhite,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = displaySubtitle,
                            color = TextMuted,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    // Duration
                    if (durationLabel != null) {
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = durationLabel,
                            color = if (isCurrent) accent else TextMuted,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }

                    // Options button
                    Box {
                        IconButton(
                            onClick = { activeMenu = file.uri },
                            enabled = !busy,
                            modifier = Modifier.size(40.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.MoreHoriz,
                                contentDescription = "Opciones de $displayTitle",
                                tint = TextMuted,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        DropdownMenu(
                            expanded = activeMenu == file.uri,
                            onDismissRequest = { activeMenu = null },
                            containerColor = panel
                        ) {
                            if (!video) {
                                DropdownMenuItem(
                                    leadingIcon = { Icon(Icons.Rounded.Edit, null, tint = accent, modifier = Modifier.size(18.dp)) },
                                    text = { Text("Completar metadatos", color = TextWhite) },
                                    onClick = {
                                        activeMenu = null
                                        val cached = resolvedSongs[file.uri]
                                        if (cached != null) {
                                            editing = file to cached
                                        } else {
                                            busy = true
                                            scope.launch {
                                                try {
                                                    val opened = downloads.openDownloadedAudio(file)
                                                    editing = file to opened
                                                } catch (cancelled: CancellationException) {
                                                    throw cancelled
                                                } catch (_: Exception) {
                                                    message = "No se pudo leer este audio."
                                                } finally {
                                                    busy = false
                                                }
                                            }
                                        }
                                    }
                                )
                            }
                            DropdownMenuItem(
                                leadingIcon = {
                                    Icon(Icons.Rounded.DeleteOutline, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                                },
                                text = { Text("Eliminar archivo", color = MaterialTheme.colorScheme.error) },
                                onClick = { activeMenu = null; confirming = file }
                            )
                        }
                    }
                }
            }
        }
    }

    confirming?.let { file ->
        val title = resolvedSongs[file.uri]?.title?.takeIf { it.isNotBlank() } ?: file.title
        AlertDialog(
            onDismissRequest = { confirming = null },
            containerColor = panel,
            title = { Text("Eliminar descarga", color = TextWhite) },
            text = { Text("«$title» se borrará de su carpeta y de Descargadas.", color = TextMuted) },
            dismissButton = { TextButton(onClick = { confirming = null }) { Text("Cancelar", color = accent) } },
            confirmButton = {
                TextButton(onClick = {
                    confirming = null
                    busy = true
                    scope.launch {
                        try {
                            downloads.delete(file)?.let(onDeletedAudio)
                            message = null
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            message = "No se pudo eliminar el archivo. Revisa los permisos de la carpeta."
                        } finally {
                            busy = false
                        }
                    }
                }) { Text("Eliminar", color = MaterialTheme.colorScheme.error) }
            }
        )
    }

    editing?.let { (file, song) ->
        MetadataCompletionSheet(
            song = song,
            onDismiss = { editing = null },
            onSaved = {
                scope.launch {
                    try {
                        val updated = downloads.openDownloadedAudio(file)
                        downloads.refreshDownloadTitle(file.uri, updated.title)
                        resolvedSongs = resolvedSongs + (file.uri to updated)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        message = "Yang guardó los metadatos, pero no pudo actualizar el título de la lista."
                    }
                }
                editing = null
            }
        )
    }
}

private fun formatDownloadDuration(durationMs: Long): String {
    val totalSeconds = (durationMs / 1000L).coerceAtLeast(0L)
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0) "%d:%02d:%02d".format(hours, minutes, seconds)
    else "%d:%02d".format(minutes, seconds)
}
