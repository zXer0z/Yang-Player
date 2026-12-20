package com.yang.player.ui.screens

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yang.player.crossmix.CrossmixAnalysisRepository
import com.yang.player.data.ListeningHistoryStore
import com.yang.player.data.ListeningSource
import com.yang.player.data.TrackListeningStats
import com.yang.player.data.YangWrappedSummary
import com.yang.player.data.buildYangWrapped
import com.yang.player.model.Song
import com.yang.player.ui.theme.LocalArtworkAccent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

private data class ArtistListening(val name: String, val ms: Long, val plays: Long)
private data class ResolvedTrackEntry(
    val id: String,
    val song: Song,
    val stats: TrackListeningStats,
    val source: ListeningSource
)

@Composable
fun StatisticsScreen(
    songs: List<Song>,
    initialFilter: ListeningSource = ListeningSource.ALL,
    bottomPadding: Dp,
    onBack: () -> Unit,
    onPlay: (Song) -> Unit
) {
    val context = LocalContext.current
    val profile by remember { ListeningHistoryStore.get(context) }.profile.collectAsState()
    val accent = LocalArtworkAccent.current
    val byId = remember(songs) { songs.associateBy { it.id } }
    var wrappedSummary by remember { mutableStateOf<YangWrappedSummary?>(null) }
    val hasAnyListening = remember(profile) { profile.tracks.values.any { it.listenedMs > 0L } }

    wrappedSummary?.let { summary ->
        YangWrappedOverlay(
            summary = summary,
            onClose = { wrappedSummary = null },
            onPlaySong = onPlay
        )
    }

    var openWrappedRequested by remember { mutableStateOf(false) }
    LaunchedEffect(openWrappedRequested, profile, songs) {
        if (!openWrappedRequested) return@LaunchedEffect
        val built = withContext(Dispatchers.IO) {
            buildYangWrapped(
                profile = profile,
                knownSongs = songs,
                mixMetaOf = { song -> CrossmixAnalysisRepository.readCachedTrackMeta(context, song) }
            )
        }
        wrappedSummary = built
        openWrappedRequested = false
    }

    var selectedSource by rememberSaveable {
        val hasInitial = initialFilter == ListeningSource.ALL ||
            profile.tracks.entries.any { it.value.listenedMs > 0 && it.value.resolvedSource(it.key, byId[it.key]) == initialFilter }
        val hasAny = profile.tracks.values.any { it.listenedMs > 0 }
        mutableStateOf(if (!hasInitial && hasAny) ListeningSource.ALL else initialFilter)
    }

    val filteredEntries = remember(profile, byId, selectedSource) {
        profile.tracks.entries.filter { (id, stats) ->
            stats.listenedMs > 0 &&
                (selectedSource == ListeningSource.ALL || stats.resolvedSource(id, byId[id]) == selectedSource)
        }
    }

    val totalTime = remember(filteredEntries) { filteredEntries.sumOf { it.value.listenedMs } }
    val plays = remember(filteredEntries) { filteredEntries.sumOf { it.value.playCount.toLong() } }
    val trackCount = filteredEntries.size

    val resolvedEntries = remember(filteredEntries, byId) {
        filteredEntries.mapNotNull { (id, stats) ->
            val known = byId[id]
            val song = known ?: stats.toSongOrNull(id) ?: return@mapNotNull null
            ResolvedTrackEntry(id, song, stats, stats.resolvedSource(id, known))
        }
    }

    val topSongs = remember(resolvedEntries) {
        resolvedEntries
            .sortedWith(
                compareByDescending<ResolvedTrackEntry> { it.stats.playCount }
                    .thenByDescending { it.stats.listenedMs }
            )
            .take(10)
    }

    val artists = remember(resolvedEntries) {
        resolvedEntries
            .filter { it.song.artist.isNotBlank() }
            .groupBy { it.song.artist.trim().lowercase(Locale.ROOT) }
            .map { (_, entries) ->
                ArtistListening(
                    name = entries.first().song.artist,
                    ms = entries.sumOf { it.stats.listenedMs },
                    plays = entries.sumOf { it.stats.playCount.toLong() }
                )
            }
            .sortedByDescending { it.ms }
            .take(10)
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 22.dp, end = 22.dp, top = 12.dp, bottom = bottomPadding + 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Volver", tint = accent) }
                Spacer(Modifier.width(8.dp))
                Text("Estadísticas", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold)
            }
        }
        item {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ListeningSource.entries.forEach { source ->
                    val isSelected = source == selectedSource
                    val bg by animateColorAsState(
                        targetValue = if (isSelected) Color.White.copy(alpha = 0.92f) else Color.White.copy(alpha = 0.07f),
                        animationSpec = tween(220),
                        label = "stats_source_bg"
                    )
                    val fg by animateColorAsState(
                        targetValue = if (isSelected) Color(0xFF101216) else Color.White.copy(alpha = 0.65f),
                        animationSpec = tween(220),
                        label = "stats_source_fg"
                    )
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(20.dp))
                            .background(bg)
                            .clickable { selectedSource = source }
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = source.label,
                            color = fg,
                            fontSize = 13.sp,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium
                        )
                    }
                }
            }
        }
        if (hasAnyListening) item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(
                        Brush.linearGradient(
                            listOf(accent.copy(alpha = 0.28f), accent.copy(alpha = 0.08f))
                        )
                    )
                    .border(1.dp, accent.copy(alpha = 0.42f), RoundedCornerShape(22.dp))
                    .clickable { openWrappedRequested = true }
                    .padding(horizontal = 18.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(accent.copy(alpha = 0.24f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Rounded.AutoAwesome, null, tint = Color.White, modifier = Modifier.size(22.dp))
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("Tu Yang Wrapped", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Text(
                        "Revive tus historias y comparte tu tarjeta",
                        color = Color.White.copy(alpha = 0.72f),
                        fontSize = 12.sp
                    )
                }
            }
        }
        item {
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(accent.copy(alpha = .10f)).padding(22.dp),
                verticalArrangement = Arrangement.spacedBy(15.dp)
            ) {
                Text(listeningTime(totalTime), color = Color.White, fontSize = 32.sp, fontWeight = FontWeight.Bold)
                Text(
                    if (selectedSource == ListeningSource.ALL) "de música escuchada en total"
                    else "de música escuchada en ${selectedSource.label}",
                    color = Color.White.copy(alpha = .6f),
                    fontSize = 14.sp
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(26.dp)) {
                    Column {
                        Text(plays.toString(), color = accent, fontSize = 23.sp, fontWeight = FontWeight.Bold)
                        Text("reproducciones", color = Color.White.copy(alpha = .5f), fontSize = 12.sp)
                    }
                    Column {
                        Text(trackCount.toString(), color = accent, fontSize = 23.sp, fontWeight = FontWeight.Bold)
                        Text("canciones", color = Color.White.copy(alpha = .5f), fontSize = 12.sp)
                    }
                }
            }
        }
        if (filteredEntries.isEmpty()) item {
            Text(
                if (selectedSource == ListeningSource.ALL) "Escucha tu primera canción para empezar a construir tu historial."
                else "Todavía no hay reproducciones registradas en ${selectedSource.label}.",
                color = Color.White.copy(alpha = .55f),
                fontSize = 15.sp
            )
        }
        if (topSongs.isNotEmpty()) item {
            Text("Canciones más escuchadas", color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 12.dp))
        }
        itemsIndexed(topSongs, key = { _, entry -> "song:${entry.id}" }) { index, entry ->
            val sourceSuffix = if (selectedSource == ListeningSource.ALL) " · ${entry.source.label}" else ""
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable { onPlay(entry.song) }
                    .background(Color.White.copy(alpha = .035f)).padding(15.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("${index + 1}", color = accent, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(entry.song.title, color = Color.White, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(entry.song.artist, color = Color.White.copy(alpha = .5f), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        "${entry.stats.playCount} reproducciones · ${listeningTime(entry.stats.listenedMs)}$sourceSuffix",
                        color = accent.copy(alpha = .8f),
                        fontSize = 11.sp
                    )
                }
            }
        }
        if (artists.isNotEmpty()) item {
            Text("Artistas que más escuchas", color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 14.dp))
        }
        itemsIndexed(artists, key = { _, artist -> "artist:${artist.name}" }) { index, artist ->
            Column(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth()) {
                    Text("${index + 1}. ${artist.name}", color = Color.White, fontSize = 14.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(listeningTime(artist.ms), color = accent, fontSize = 12.sp)
                }
                Box(Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)).background(Color.White.copy(alpha = .06f))) {
                    Box(Modifier.fillMaxWidth((artist.ms.toFloat() / artists.first().ms.coerceAtLeast(1)).coerceIn(0f, 1f)).fillMaxHeight().background(accent.copy(alpha = .6f)))
                }
            }
        }
    }
}

private fun listeningTime(ms: Long): String {
    if (ms in 1..59_999) return "<1 min"
    val minutes = ms / 60_000
    return if (minutes < 60) "$minutes min" else "${minutes / 60} h ${minutes % 60} min"
}
