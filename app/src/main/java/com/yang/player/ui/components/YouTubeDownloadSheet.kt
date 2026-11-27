package com.yang.player.ui.components

import android.Manifest
import android.os.Build
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import androidx.media3.common.util.UnstableApi
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.yang.player.data.ThemeMode
import com.yang.player.model.Song
import com.yang.player.online.DownloadKind
import com.yang.player.online.YouTubeDownloadOption
import com.yang.player.online.YouTubeDownloadOptions
import com.yang.player.online.YouTubeDownloads
import com.yang.player.online.cleanDownloadArtist
import com.yang.player.ui.theme.ArtworkPalette
import com.yang.player.ui.theme.BackgroundDark
import com.yang.player.ui.theme.LocalArtworkAccent
import com.yang.player.ui.theme.TextMuted
import com.yang.player.ui.theme.TextWhite
import com.yang.player.ui.theme.overlaySurface
import kotlinx.coroutines.CancellationException

@UnstableApi
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun YouTubeDownloadSheet(
    song: Song,
    palette: ArtworkPalette,
    themeMode: ThemeMode,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val downloads = remember(context) { YouTubeDownloads.get(context) }
    val status by downloads.status.collectAsState()
    val accent = LocalArtworkAccent.current
    var folder by remember { mutableStateOf(downloads.folder()) }
    var folderError by remember { mutableStateOf(false) }
    var hasNotifications by remember { mutableStateOf(NotificationManagerCompat.from(context).areNotificationsEnabled()) }
    val notificationRequest = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        hasNotifications = NotificationManagerCompat.from(context).areNotificationsEnabled()
    }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            folderError = runCatching { downloads.chooseFolder(uri) }.isFailure
            folder = downloads.folder()
        }
    }
    var kind by rememberSaveable(song.id) { mutableStateOf(DownloadKind.AUDIO) }
    var selectedId by rememberSaveable(song.id) { mutableStateOf<String?>(null) }
    var showQualities by remember { mutableStateOf(false) }
    var complete by rememberSaveable(song.id) { mutableStateOf(true) }
    var options by remember(song.id) { mutableStateOf(emptyList<YouTubeDownloadOption>()) }
    var loading by remember(song.id) { mutableStateOf(true) }
    var failed by remember(song.id) { mutableStateOf(false) }
    var attempt by remember(song.id) { mutableIntStateOf(0) }
    LaunchedEffect(song.mediaUri, attempt) {
        loading = true
        failed = false
        try {
            options = YouTubeDownloadOptions.load(song.mediaUri, refresh = attempt != 0)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        } finally {
            loading = false
        }
    }
    val choices = options.filter { it.kind == kind }
    val selected = choices.firstOrNull { it.id == selectedId } ?: choices.firstOrNull()
    val running = status?.running == true
    val sheetColor = overlaySurface(themeMode, palette, accent)
    val cardColor = Color.White.copy(alpha = if (themeMode == ThemeMode.OLED_BLACK) .07f else .06f)
    val cardBorder = Color.White.copy(alpha = .10f)
    val cleanArtist = remember(song.artist) { cleanDownloadArtist(song.artist) }
    val folderName = remember(folder) {
        folder?.let { runCatching { DocumentsContract.getTreeDocumentId(it).substringAfter(':') }.getOrNull() }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = sheetColor,
        dragHandle = null,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    ) {
        Box(Modifier.fillMaxWidth()) {
            ArtworkBlurBackdrop(palette, themeMode, accent, Modifier.matchParentSize(), dim = .48f)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp)
                    .padding(top = 12.dp, bottom = 22.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // Seamless drag handle inside the backdrop
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .size(width = 40.dp, height = 4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(Color.White.copy(alpha = .28f))
                )

                // Track / Video preview header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(56.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color.White.copy(alpha = .08f))
                            .border(1.dp, Color.White.copy(alpha = .12f), RoundedCornerShape(14.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (kind == DownloadKind.AUDIO) Icons.Rounded.MusicNote else Icons.Rounded.Videocam,
                            contentDescription = null,
                            tint = Color.White.copy(alpha = .28f),
                            modifier = Modifier.size(26.dp)
                        )
                        if (!song.artworkUri.isNullOrBlank()) {
                            AsyncImage(
                                model = ImageRequest.Builder(context).data(song.artworkUri).crossfade(true).build(),
                                contentDescription = song.title,
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop
                            )
                        }
                    }
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "DESCARGAR",
                            color = accent,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.sp
                        )
                        Text(
                            text = song.title,
                            color = TextWhite,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (cleanArtist.isNotBlank()) {
                            Text(
                                text = cleanArtist,
                                color = TextMuted,
                                fontSize = 13.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                // Audio / Video segmented pill
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(cardColor)
                        .border(1.dp, cardBorder, RoundedCornerShape(16.dp))
                        .padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    listOf(
                        Triple(DownloadKind.AUDIO, "Audio", Icons.Rounded.MusicNote),
                        Triple(DownloadKind.VIDEO, "Video", Icons.Rounded.Videocam)
                    ).forEach { (type, label, icon) ->
                        val active = kind == type
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (active) accent.copy(alpha = .22f) else Color.Transparent)
                                .then(
                                    if (active) Modifier.border(1.dp, accent.copy(alpha = .45f), RoundedCornerShape(12.dp))
                                    else Modifier
                                )
                                .clickable(enabled = !running) {
                                    kind = type
                                    selectedId = null
                                }
                                .padding(vertical = 10.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = icon,
                                contentDescription = null,
                                tint = if (active) accent else TextMuted,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(7.dp))
                            Text(
                                text = label,
                                color = if (active) TextWhite else TextMuted,
                                fontSize = 14.sp,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium
                            )
                        }
                    }
                }

                // Unified options card: Quality + Destination Folder + Auto-metadata
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(cardColor)
                        .border(1.dp, cardBorder, RoundedCornerShape(20.dp))
                ) {
                    // Quality selector row
                    when {
                        selected != null -> {
                            Box {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable(enabled = !running) { showQualities = true }
                                        .padding(horizontal = 16.dp, vertical = 14.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(34.dp)
                                            .clip(CircleShape)
                                            .background(accent.copy(alpha = .15f)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = if (kind == DownloadKind.AUDIO) Icons.Rounded.GraphicEq else Icons.Rounded.HighQuality,
                                            contentDescription = null,
                                            tint = accent,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                    Spacer(Modifier.width(12.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text("Calidad", color = TextWhite, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                        Text(
                                            text = "${choices.size} opciones disponibles",
                                            color = TextMuted,
                                            fontSize = 12.sp
                                        )
                                    }
                                    Row(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(accent.copy(alpha = .14f))
                                            .padding(horizontal = 10.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "${selected.label} · ${selected.extension.uppercase()}",
                                            color = accent,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Icon(
                                            imageVector = Icons.Rounded.KeyboardArrowDown,
                                            contentDescription = null,
                                            tint = accent,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                                YangDropdownMenu(
                                    expanded = showQualities,
                                    onDismissRequest = { showQualities = false },
                                    surface = sheetColor
                                ) {
                                    choices.forEach { option ->
                                        val isCurrent = option == selected
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    text = "${option.label} · ${option.extension.uppercase()}",
                                                    color = if (isCurrent) accent else TextWhite,
                                                    fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal
                                                )
                                            },
                                            trailingIcon = if (isCurrent) {
                                                { Icon(Icons.Rounded.Check, null, tint = accent, modifier = Modifier.size(18.dp)) }
                                            } else null,
                                            onClick = {
                                                selectedId = option.id
                                                showQualities = false
                                            }
                                        )
                                    }
                                }
                            }
                        }
                        loading -> Box(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                            VideoFeedStatus("Buscando calidades…", accent, loading = true)
                        }
                        failed -> Box(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                            VideoFeedStatus("No se pudieron consultar las calidades.", accent, action = "Reintentar") { attempt++ }
                        }
                        else -> Box(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                            VideoFeedStatus("No hay calidades disponibles para esta opción.", accent)
                        }
                    }

                    HorizontalDivider(color = Color.White.copy(alpha = .07f), thickness = 0.5.dp, modifier = Modifier.padding(horizontal = 16.dp))

                    // Folder selector row
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !running) { folderPicker.launch(folder) }
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(accent.copy(alpha = .15f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Rounded.FolderOpen, contentDescription = null, tint = accent, modifier = Modifier.size(18.dp))
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("Carpeta de destino", color = TextWhite, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                            Text(
                                text = folderName ?: "Elegir carpeta de descarga",
                                color = if (folderName != null) TextMuted else accent,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Text(
                            text = if (folderName != null) "Cambiar" else "Elegir",
                            color = accent,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    if (kind == DownloadKind.AUDIO) {
                        HorizontalDivider(color = Color.White.copy(alpha = .07f), thickness = 0.5.dp, modifier = Modifier.padding(horizontal = 16.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = !running) { complete = !complete }
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .background(accent.copy(alpha = .15f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = accent, modifier = Modifier.size(18.dp))
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text("Completar metadatos y letras", color = TextWhite, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                Text("Apple Music, LRCLIB y portada", color = TextMuted, fontSize = 12.sp)
                            }
                            Spacer(Modifier.width(8.dp))
                            Switch(
                                checked = complete,
                                onCheckedChange = { complete = it },
                                enabled = !running,
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = BackgroundDark,
                                    checkedTrackColor = accent,
                                    uncheckedThumbColor = TextMuted,
                                    uncheckedTrackColor = Color.White.copy(alpha = .12f),
                                    uncheckedBorderColor = Color.White.copy(alpha = .18f)
                                )
                            )
                        }
                    }
                }

                if (folderError) {
                    Text("Android no concedió acceso a esa carpeta.", color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                }

                if (Build.VERSION.SDK_INT >= 33 && !hasNotifications) {
                    OutlinedButton(
                        onClick = { notificationRequest.launch(Manifest.permission.POST_NOTIFICATIONS) },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, accent.copy(alpha = .35f)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = accent)
                    ) {
                        Icon(Icons.Rounded.NotificationsActive, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Activar notificaciones de progreso", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                }

                // Active / recent download status banner
                status?.let { current ->
                    if (current.running || current.title == song.title) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(accent.copy(alpha = .12f))
                                .border(1.dp, accent.copy(alpha = .28f), RoundedCornerShape(16.dp))
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = current.stage,
                                    color = TextWhite,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.weight(1f)
                                )
                                current.progress?.let { pct ->
                                    Text("$pct%", color = accent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                            if (current.running) {
                                if (current.progress == null) {
                                    LinearProgressIndicator(
                                        modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)),
                                        color = accent,
                                        trackColor = Color.White.copy(alpha = .12f)
                                    )
                                } else {
                                    LinearProgressIndicator(
                                        progress = { current.progress / 100f },
                                        modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)),
                                        color = accent,
                                        trackColor = Color.White.copy(alpha = .12f)
                                    )
                                }
                            }
                        }
                    }
                }

                // Primary Action Button
                if (running) {
                    OutlinedButton(
                        onClick = downloads::cancel,
                        modifier = Modifier.fillMaxWidth().height(52.dp),
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, accent.copy(alpha = .45f)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = accent)
                    ) {
                        Icon(Icons.Rounded.Close, contentDescription = null, modifier = Modifier.size(19.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Cancelar descarga", fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    }
                } else {
                    Button(
                        onClick = {
                            val destination = folder ?: return@Button
                            val option = selected ?: return@Button
                            downloads.start(song, option.id, destination, complete)
                        },
                        modifier = Modifier.fillMaxWidth().height(52.dp),
                        enabled = folder != null && selected != null,
                        shape = RoundedCornerShape(16.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = accent,
                            contentColor = BackgroundDark,
                            disabledContainerColor = Color.White.copy(alpha = .08f),
                            disabledContentColor = TextMuted
                        )
                    ) {
                        Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = if (kind == DownloadKind.AUDIO) "Descargar audio" else "Descargar video",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}
