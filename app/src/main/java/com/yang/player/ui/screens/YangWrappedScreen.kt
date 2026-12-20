package com.yang.player.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.yang.player.data.YangWrappedSummary
import com.yang.player.data.formatWrappedTime
import com.yang.player.model.Song
import com.yang.player.ui.components.YangWrappedShareCard
import com.yang.player.ui.theme.LocalArtworkAccent
import kotlinx.coroutines.launch

@Composable
internal fun YangWrappedOverlay(
    summary: YangWrappedSummary,
    onClose: () -> Unit,
    onPlaySong: (Song) -> Unit
) {
    val context = LocalContext.current
    val accent = LocalArtworkAccent.current
    val scope = rememberCoroutineScope()
    val totalSlides = 5
    var slide by remember { mutableIntStateOf(0) }
    var sharing by remember { mutableStateOf(false) }

    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        BackHandler(onBack = onClose)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        listOf(
                            accent.copy(alpha = 0.34f).compositeOverBlack(),
                            Color(0xFF0E1016),
                            Color(0xFF07080B)
                        )
                    )
                )
                .pointerInput(slide) {
                    detectTapGestures { offset ->
                        if (offset.x < size.width * 0.30f) {
                            if (slide > 0) slide--
                        } else if (slide < totalSlides - 1) {
                            slide++
                        }
                    }
                }
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 24.dp, vertical = 14.dp)
            ) {
                // Segmented story progress bars
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    repeat(totalSlides) { index ->
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(3.dp)
                                .clip(CircleShape)
                                .background(
                                    if (index <= slide) Color.White else Color.White.copy(alpha = 0.22f)
                                )
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "YANG WRAPPED ${summary.yearLabel}",
                        color = Color.White.copy(alpha = 0.85f),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.4.sp,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = onClose) {
                        Icon(Icons.Rounded.Close, "Cerrar", tint = Color.White)
                    }
                }

                AnimatedContent(
                    targetState = slide,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    transitionSpec = {
                        val forward = targetState >= initialState
                        (fadeIn() + slideInHorizontally { if (forward) it / 4 else -it / 4 }) togetherWith
                            (fadeOut() + slideOutHorizontally { if (forward) -it / 4 else it / 4 })
                    },
                    label = "wrappedSlide"
                ) { index ->
                    when (index) {
                        0 -> WrappedIntroSlide(summary, accent)
                        1 -> WrappedPersonaSlide(summary, accent)
                        2 -> WrappedTopArtistSlide(summary, accent)
                        3 -> WrappedTopTrackSlide(summary, accent, onPlay = {
                            summary.topTrack?.song?.let {
                                onClose()
                                onPlaySong(it)
                            }
                        })
                        else -> WrappedTopFiveSlide(
                            summary = summary,
                            accent = accent,
                            sharing = sharing,
                            onShare = {
                                if (!sharing) {
                                    sharing = true
                                    scope.launch {
                                        runCatching {
                                            YangWrappedShareCard.share(context, summary, accent.toArgb())
                                        }
                                        sharing = false
                                    }
                                }
                            }
                        )
                    }
                }

                Text(
                    text = if (slide < totalSlides - 1) "Toca a los lados para navegar · ${slide + 1}/$totalSlides"
                    else "Gracias por escuchar con Yang · $totalSlides/$totalSlides",
                    color = Color.White.copy(alpha = 0.45f),
                    fontSize = 11.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
                )
            }
        }
    }
}

@Composable
private fun WrappedIntroSlide(summary: YangWrappedSummary, accent: Color) {
    Column(
        modifier = Modifier.fillMaxSize().padding(vertical = 24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text("Tu año en música", color = Color.White.copy(alpha = 0.68f), fontSize = 16.sp)
        Spacer(Modifier.height(14.dp))
        Text(
            formatWrappedTime(summary.totalMs),
            color = Color.White,
            fontSize = 48.sp,
            fontWeight = FontWeight.ExtraBold,
            textAlign = TextAlign.Center
        )
        Text(
            "escuchados en total",
            color = accent,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(top = 6.dp)
        )
        Spacer(Modifier.height(36.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            WrappedMiniMetric(summary.totalPlays.toString(), "reproducciones", accent, Modifier.weight(1f))
            WrappedMiniMetric(summary.uniqueTracks.toString(), "canciones", accent, Modifier.weight(1f))
            WrappedMiniMetric(summary.uniqueArtists.toString(), "artistas", accent, Modifier.weight(1f))
        }
    }
}

@Composable
private fun WrappedPersonaSlide(summary: YangWrappedSummary, accent: Color) {
    val maxSource = summary.sourceBreakdown.firstOrNull()?.second?.coerceAtLeast(1L) ?: 1L
    Column(
        modifier = Modifier.fillMaxSize().padding(vertical = 24.dp),
        verticalArrangement = Arrangement.Center
    ) {
        Text("Tu personalidad musical", color = accent, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text(summary.personaTitle, color = Color.White, fontSize = 36.sp, fontWeight = FontWeight.ExtraBold)
        Spacer(Modifier.height(8.dp))
        Text(summary.personaSubtitle, color = Color.White.copy(alpha = 0.72f), fontSize = 15.sp, lineHeight = 22.sp)

        Spacer(Modifier.height(18.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            summary.peakHour?.let { hr ->
                WrappedChip("Hora pico: ${String.format("%02d:00", hr)}", accent)
            }
            summary.avgBpm?.let { bpm ->
                WrappedChip("$bpm BPM prom.", accent)
            }
            summary.favoriteVibe?.let { vibe ->
                WrappedChip(vibe, accent)
            }
        }

        if (summary.sourceBreakdown.isNotEmpty()) {
            Spacer(Modifier.height(36.dp))
            Text("Tus fuentes", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(14.dp))
            summary.sourceBreakdown.forEach { (source, ms) ->
                Column(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(source.label, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        Text(formatWrappedTime(ms), color = accent, fontSize = 13.sp)
                    }
                    Spacer(Modifier.height(6.dp))
                    Box(
                        Modifier.fillMaxWidth().height(8.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.08f))
                    ) {
                        Box(
                            Modifier.fillMaxWidth((ms.toFloat() / maxSource).coerceIn(0.05f, 1f))
                                .fillMaxHeight()
                                .clip(CircleShape)
                                .background(accent)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun WrappedTopArtistSlide(summary: YangWrappedSummary, accent: Color) {
    val artist = summary.topArtist
    Column(
        modifier = Modifier.fillMaxSize().padding(vertical = 24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text("TU ARTISTA #1", color = accent, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.6.sp)
        Spacer(Modifier.height(26.dp))
        Box(
            modifier = Modifier
                .size(210.dp)
                .clip(CircleShape)
                .background(accent.copy(alpha = 0.16f))
                .border(2.dp, accent.copy(alpha = 0.45f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            if (!artist?.artworkUri.isNullOrBlank()) {
                AsyncImage(artist?.artworkUri, null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            } else {
                Icon(Icons.Rounded.Person, null, tint = accent, modifier = Modifier.size(84.dp))
            }
        }
        Spacer(Modifier.height(28.dp))
        Text(
            artist?.name ?: "Tu artista favorito",
            color = Color.White,
            fontSize = 32.sp,
            fontWeight = FontWeight.ExtraBold,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        if (artist != null) {
            Spacer(Modifier.height(10.dp))
            Text(
                "${formatWrappedTime(artist.listenedMs)} · ${artist.plays} reproducciones",
                color = Color.White.copy(alpha = 0.7f),
                fontSize = 15.sp
            )
        }
    }
}

@Composable
private fun WrappedTopTrackSlide(summary: YangWrappedSummary, accent: Color, onPlay: () -> Unit) {
    val track = summary.topTrack
    Column(
        modifier = Modifier.fillMaxSize().padding(vertical = 24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text("TU CANCIÓN #1", color = accent, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.6.sp)
        Spacer(Modifier.height(26.dp))
        Box(
            modifier = Modifier
                .size(230.dp)
                .clip(RoundedCornerShape(28.dp))
                .background(accent.copy(alpha = 0.16f))
                .border(1.5.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(28.dp)),
            contentAlignment = Alignment.Center
        ) {
            if (!track?.song?.artworkUri.isNullOrBlank()) {
                AsyncImage(track?.song?.artworkUri, null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            } else {
                Icon(Icons.Rounded.MusicNote, null, tint = accent, modifier = Modifier.size(84.dp))
            }
        }
        Spacer(Modifier.height(26.dp))
        Text(
            track?.song?.title ?: "Sin datos",
            color = Color.White,
            fontSize = 26.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        if (track != null) {
            Text(
                track.song.artist,
                color = Color.White.copy(alpha = 0.65f),
                fontSize = 16.sp,
                modifier = Modifier.padding(top = 6.dp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                "${track.plays} reproducciones · ${formatWrappedTime(track.listenedMs)}",
                color = accent,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(top = 10.dp)
            )
            Spacer(Modifier.height(22.dp))
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.12f))
                    .border(1.dp, Color.White.copy(alpha = 0.22f), CircleShape)
                    .clickable(onClick = onPlay)
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(Icons.Rounded.PlayArrow, null, tint = Color.White, modifier = Modifier.size(18.dp))
                Text("Reproducir ahora", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun WrappedTopFiveSlide(
    summary: YangWrappedSummary,
    accent: Color,
    sharing: Boolean,
    onShare: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(vertical = 18.dp),
        verticalArrangement = Arrangement.Center
    ) {
        Text("Tu Top 5", color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.ExtraBold)
        Spacer(Modifier.height(16.dp))
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            summary.topTracks.take(5).forEachIndexed { index, track ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(Color.White.copy(alpha = 0.06f))
                        .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(18.dp))
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text("${index + 1}", color = accent, fontSize = 18.sp, fontWeight = FontWeight.ExtraBold, modifier = Modifier.width(20.dp))
                    Box(
                        Modifier.size(44.dp).clip(RoundedCornerShape(10.dp)).background(Color.White.copy(alpha = 0.08f)),
                        contentAlignment = Alignment.Center
                    ) {
                        if (!track.song.artworkUri.isNullOrBlank()) {
                            AsyncImage(track.song.artworkUri, null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        } else {
                            Icon(Icons.Rounded.MusicNote, null, tint = Color.White.copy(alpha = 0.3f))
                        }
                    }
                    Column(Modifier.weight(1f)) {
                        Text(track.song.title, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${track.song.artist} · ${track.plays} plays", color = Color.White.copy(alpha = 0.55f), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        Spacer(Modifier.height(26.dp))
        Button(
            onClick = onShare,
            enabled = !sharing,
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = Color(0xFF0E1015)),
            modifier = Modifier.fillMaxWidth().height(52.dp)
        ) {
            if (sharing) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = Color(0xFF0E1015))
                Spacer(Modifier.width(10.dp))
                Text("Generando tarjeta…", fontWeight = FontWeight.Bold)
            } else {
                Icon(Icons.Rounded.Share, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Compartir tarjeta (9:16)", fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun WrappedMiniMetric(value: String, label: String, accent: Color, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .background(Color.White.copy(alpha = 0.06f))
            .border(1.dp, Color.White.copy(alpha = 0.09f), RoundedCornerShape(18.dp))
            .padding(vertical = 14.dp, horizontal = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(value, color = accent, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold)
        Text(label, color = Color.White.copy(alpha = 0.6f), fontSize = 11.sp, maxLines = 1)
    }
}

@Composable
private fun WrappedChip(label: String, accent: Color) {
    Box(
        modifier = Modifier
            .clip(CircleShape)
            .background(accent.copy(alpha = 0.16f))
            .border(1.dp, accent.copy(alpha = 0.38f), CircleShape)
            .padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Text(label, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
    }
}

private fun Color.compositeOverBlack(): Color {
    val a = alpha
    return Color(red = red * a + 0.04f * (1f - a), green = green * a + 0.05f * (1f - a), blue = blue * a + 0.07f * (1f - a), alpha = 1f)
}
