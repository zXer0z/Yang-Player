package com.yang.player.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.yang.player.model.Song
import com.yang.player.ui.theme.LocalArtworkAccent
import com.yang.player.ui.theme.SurfaceCard
import com.yang.player.ui.theme.TextMuted
import com.yang.player.ui.theme.TextWhite

@Composable
internal fun <T> YouTubeTabs(entries: List<T>, selected: T, title: (T) -> String, onSelect: (T) -> Unit) {
    val accent = LocalArtworkAccent.current
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup().padding(horizontal = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        for (entry in entries) {
            val active = selected == entry
            Box(
                Modifier.clip(CircleShape)
                    .background(if (active) accent.copy(alpha = .18f) else Color.White.copy(alpha = .065f))
                    .selectable(active, role = Role.Tab) { onSelect(entry) }
                    .heightIn(min = 38.dp).padding(horizontal = 14.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(title(entry), color = if (active) accent else TextWhite.copy(alpha = .8f), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
internal fun YouTubeThumbnail(song: Song, modifier: Modifier = Modifier) {
    val thumbnail = song.artworkUri ?: song.id.removePrefix("yt:")
        .takeIf { song.isOnline && it.matches(Regex("[A-Za-z0-9_-]{11}")) }
        ?.let { "https://i.ytimg.com/vi/$it/mqdefault.jpg" }
    Box(modifier.clip(RoundedCornerShape(12.dp)).background(SurfaceCard)) {
        AsyncImage(thumbnail, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
        if (song.durationMs > 0) {
            Text(
                song.formattedDuration, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.align(Alignment.BottomEnd).padding(4.dp)
                    .clip(RoundedCornerShape(5.dp)).background(Color.Black.copy(alpha = .78f)).padding(horizontal = 4.dp, vertical = 2.dp)
            )
        }
    }
}

@Composable
internal fun YouTubeBrowseRow(
    title: String,
    subtitle: String,
    image: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    circle: Boolean = false,
    song: Song? = null,
    actions: @Composable (() -> Unit)? = null
) {
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable(onClick = onClick).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (song != null) {
            YouTubeThumbnail(song, Modifier.width(112.dp).aspectRatio(16f / 9f))
        } else {
            AsyncImage(image, null, Modifier.size(52.dp).clip(if (circle) CircleShape else RoundedCornerShape(10.dp))
                .background(SurfaceCard), contentScale = ContentScale.Crop)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, color = TextWhite, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (subtitle.isNotBlank()) {
                Text(subtitle, color = TextMuted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        actions?.invoke()
    }
}

@Composable
internal fun YouTubeItemMenu(
    song: Song,
    saved: Boolean,
    onSave: (Song) -> Unit,
    onHide: ((Song, Boolean) -> Unit)? = null
) {
    var open by remember(song.id) { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }, modifier = Modifier.size(44.dp)) {
            Icon(Icons.Rounded.MoreVert, "Opciones de ${song.title}", tint = TextWhite.copy(alpha = .8f))
        }
        YangDropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text(if (saved) "Quitar de Ver más tarde" else "Ver más tarde") }, onClick = {
                open = false
                onSave(song)
            })
            if (onHide != null) {
                DropdownMenuItem(text = { Text("No me interesa") }, onClick = {
                    open = false
                    onHide(song, false)
                })
                if (song.artist.isNotBlank()) {
                    DropdownMenuItem(text = { Text("Mostrar menos de este canal") }, onClick = {
                        open = false
                        onHide(song, true)
                    })
                }
            }
        }
    }
}

internal fun youtubeTime(ms: Long): String {
    val seconds = (ms.coerceAtLeast(0L) / 1_000L)
    val clock = "${seconds / 60 % 60}:${(seconds % 60).toString().padStart(2, '0')}"
    return if (seconds >= 3_600) "${seconds / 3_600}:${clock.padStart(5, '0')}" else clock
}
