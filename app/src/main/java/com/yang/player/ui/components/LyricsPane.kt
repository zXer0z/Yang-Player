package com.yang.player.ui.components

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.util.UnstableApi
import com.yang.player.lyrics.LyricEffects
import com.yang.player.lyrics.LyricLine
import com.yang.player.lyrics.LyricsDocument
import com.yang.player.lyrics.LyricsLanguage
import com.yang.player.lyrics.LyricsRepository
import com.yang.player.lyrics.OnlineLyricsProviders
import com.yang.player.lyrics.OnlineLyricsResult
import com.yang.player.model.Song
import com.yang.player.ui.theme.LocalArtworkAccent
import com.yang.player.ui.theme.LocalOverlaySurface
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs

private data class LyricClockAnchor(val position: Long, val capturedAt: Long)

@androidx.annotation.OptIn(UnstableApi::class)
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LyricsPane(
    song: Song,
    positionMs: Long,
    isPlaying: Boolean,
    onClose: () -> Unit,
    onSeek: (Long) -> Unit,
    onPlayPause: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit
) {
    val context = LocalContext.current
    val view = LocalView.current
    DisposableEffect(view) {
        val targetWindow = (view.parent as? DialogWindowProvider)?.window
            ?: (context as? Activity)?.window
        val previousKeepScreenOn = view.keepScreenOn
        view.keepScreenOn = true
        targetWindow?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            view.keepScreenOn = previousKeepScreenOn
            targetWindow?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }
    val repository = remember { LyricsRepository(context) }
    val completionRepository = remember { com.yang.player.data.OnlineMetadata.get(context) }
    val completionRevision by completionRepository.changes.collectAsState()
    var providerSheetOpen by remember(song.mediaUri) { mutableStateOf(false) }
    var menuExpanded by remember { mutableStateOf(false) }
    var showOffsetBar by remember(song.id) { mutableStateOf(false) }
    var offsetMs by remember(song.id) { mutableLongStateOf(repository.getOffsetMs(song)) }
    var selectionMode by remember(song.id) { mutableStateOf(false) }
    var selectedIndices by remember(song.id) { mutableStateOf(emptySet<Int>()) }
    var sharingCard by remember { mutableStateOf(false) }

    val scope = rememberCoroutineScope()
    val accent = LocalArtworkAccent.current
    var document by remember(song.id) { mutableStateOf<LyricsDocument?>(null) }
    var selectedLanguage by remember(song.id) { mutableStateOf(repository.preferredLanguage(song)) }
    var loading by remember(song.id) { mutableStateOf(true) }
    var error by remember(song.id) { mutableStateOf<String?>(null) }
    var loadVersion by remember(song.id) { mutableStateOf(0) }
    val currentSong by rememberUpdatedState(song)
    var pickerSong by remember { mutableStateOf<Song?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val selectedSong = pickerSong ?: currentSong
            scope.launch {
                try {
                    runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                    repository.importFile(selectedSong, uri)
                    if (currentSong.id == selectedSong.id) loadVersion++
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (exception: Exception) {
                    if (currentSong.id == selectedSong.id) error = exception.message ?: "No se pudo leer el archivo"
                }
            }
        }
    }

    LaunchedEffect(song.id, song.mediaUri, loadVersion, completionRevision) {
        loading = true
        error = null
        offsetMs = repository.getOffsetMs(song)
        try {
            document = repository.load(song)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { error = "No se pudieron leer las letras de esta canción" }
        finally { loading = false }
    }

    val originalLanguage = document?.language
    val translation = document?.translation
    val translationLanguage = translation?.language
    val displayedDocument = if (translationLanguage != null && selectedLanguage == translationLanguage) translation else document

    BackHandler(onBack = {
        if (selectionMode) {
            selectionMode = false
            selectedIndices = emptySet()
        } else {
            onClose()
        }
    })

    val anchor by rememberUpdatedState(remember(positionMs, isPlaying) {
        LyricClockAnchor(positionMs, SystemClock.elapsedRealtime())
    })
    val rawClock = remember(song.id) { mutableLongStateOf(positionMs) }
    LaunchedEffect(positionMs, isPlaying) { if (!isPlaying) rawClock.longValue = positionMs }
    LaunchedEffect(song.id, isPlaying, displayedDocument?.enhanced) {
        if (isPlaying) {
            while (isActive) withFrameNanos {
                val sample = anchor
                // Bound extrapolation so buffering cannot run lyrics far ahead.
                rawClock.longValue = sample.position + (SystemClock.elapsedRealtime() - sample.capturedAt).coerceIn(0, 500)
            }
        }
    }
    val effectiveClock = remember(song.id) {
        derivedStateOf { (rawClock.longValue + offsetMs).coerceAtLeast(0L) }
    }
    val activeBreak by remember(displayedDocument) { derivedStateOf { displayedDocument?.instrumentalBreakAt(effectiveClock.value) } }
    val activeIndex by remember(displayedDocument) {
        derivedStateOf {
            if (displayedDocument?.instrumentalBreakAt(effectiveClock.value) != null) -1
            else displayedDocument?.activeIndex(effectiveClock.value) ?: -1
        }
    }
    val list = rememberLazyListState()
    val dragging by list.interactionSource.collectIsDraggedAsState()
    var follow by remember(song.id) { mutableStateOf(true) }
    LaunchedEffect(dragging) { if (dragging) follow = false }
    LaunchedEffect(activeIndex, activeBreak, follow, displayedDocument, selectionMode) {
        if (selectionMode) return@LaunchedEffect
        val target = activeBreak?.nextLineIndex ?: activeIndex
        if (follow && target >= 0) {
            list.animateScrollToItem(target, -(list.layoutInfo.viewportEndOffset * 0.28f).toInt())
        }
    }

    if (providerSheetOpen) {
        LyricsProviderSearchSheet(
            song = song,
            repository = repository,
            accent = accent,
            onDismiss = { providerSheetOpen = false },
            onApplied = { doc ->
                document = doc
                providerSheetOpen = false
                error = null
                follow = true
                selectionMode = false
                selectedIndices = emptySet()
            }
        )
    }

    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(top = 10.dp, bottom = 8.dp)) {
        Box(
            Modifier.align(Alignment.CenterHorizontally)
                .size(width = 36.dp, height = 5.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.38f))
        )
        // Compact themed top bar
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = {
                if (selectionMode) {
                    selectionMode = false
                    selectedIndices = emptySet()
                } else onClose()
            }) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Volver al reproductor", tint = Color.White)
            }
            Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                Text(
                    text = when {
                        selectionMode -> "Selecciona hasta 5 líneas"
                        displayedDocument?.enhanced == true -> "Palabra por palabra"
                        displayedDocument?.synchronized == true -> "Letras sincronizadas"
                        else -> "Letras"
                    },
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val subtitle = buildList {
                    displayedDocument?.provider?.takeIf { it.isNotBlank() }?.let(this::add)
                    if (offsetMs != 0L && displayedDocument?.synchronized == true) add(formatOffset(offsetMs))
                }.joinToString(" · ").ifBlank { song.artist }
                Text(
                    text = subtitle,
                    color = Color.White.copy(alpha = 0.58f),
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (displayedDocument != null && displayedDocument.synchronized) {
                IconButton(onClick = { showOffsetBar = !showOffsetBar }) {
                    Icon(
                        Icons.Rounded.Tune,
                        "Ajustar sincronización",
                        tint = if (showOffsetBar || offsetMs != 0L) accent else Color.White.copy(alpha = 0.78f)
                    )
                }
            }
            if (displayedDocument != null) {
                IconButton(onClick = {
                    selectionMode = !selectionMode
                    if (!selectionMode) selectedIndices = emptySet()
                }) {
                    Icon(
                        Icons.Rounded.Share,
                        "Compartir tarjeta de letra",
                        tint = if (selectionMode) accent else Color.White.copy(alpha = 0.78f)
                    )
                }
            }
            Box {
                IconButton(onClick = { menuExpanded = true }) {
                    Icon(Icons.Rounded.MoreVert, "Opciones de letras", tint = Color.White.copy(alpha = 0.78f))
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                    containerColor = LocalOverlaySurface.current
                ) {
                    DropdownMenuItem(
                        text = { Text("Buscar en proveedores (LRCLIB, KuGou…)", color = Color.White) },
                        leadingIcon = { Icon(Icons.Rounded.Search, null, tint = accent) },
                        onClick = {
                            menuExpanded = false
                            providerSheetOpen = true
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Importar archivo (.lrc, .ttml, .srt)", color = Color.White) },
                        leadingIcon = { Icon(Icons.Rounded.FolderOpen, null, tint = Color.White.copy(alpha = 0.8f)) },
                        onClick = {
                            menuExpanded = false
                            pickerSong = song
                            picker.launch(arrayOf("*/*"))
                        }
                    )
                    if (displayedDocument != null) {
                        DropdownMenuItem(
                            text = { Text("Eliminar letra", color = Color(0xFFFF8A80)) },
                            leadingIcon = { Icon(Icons.Rounded.DeleteOutline, null, tint = Color(0xFFFF8A80)) },
                            onClick = {
                                menuExpanded = false
                                scope.launch {
                                    repository.removeLyrics(song)
                                    document = null
                                    selectionMode = false
                                    selectedIndices = emptySet()
                                }
                            }
                        )
                    }
                }
            }
        }

        // Collapsible offset adjustment bar
        AnimatedVisibility(
            visible = showOffsetBar && displayedDocument?.synchronized == true,
            enter = fadeIn(tween(180)) + expandVertically(tween(220)),
            exit = fadeOut(tween(160)) + shrinkVertically(tween(200))
        ) {
            Row(
                Modifier.fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 4.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color.White.copy(alpha = 0.08f))
                    .border(1.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(16.dp))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                OffsetChip("-500") {
                    offsetMs = (offsetMs - 500L).coerceIn(-10_000L, 10_000L)
                    repository.setOffsetMs(song, offsetMs)
                }
                OffsetChip("-250") {
                    offsetMs = (offsetMs - 250L).coerceIn(-10_000L, 10_000L)
                    repository.setOffsetMs(song, offsetMs)
                }
                Box(
                    Modifier.clip(CircleShape)
                        .background(if (offsetMs != 0L) accent.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.06f))
                        .clickable {
                            offsetMs = 0L
                            repository.setOffsetMs(song, 0L)
                        }
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = formatOffset(offsetMs),
                        color = if (offsetMs != 0L) accent else Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                OffsetChip("+250") {
                    offsetMs = (offsetMs + 250L).coerceIn(-10_000L, 10_000L)
                    repository.setOffsetMs(song, offsetMs)
                }
                OffsetChip("+500") {
                    offsetMs = (offsetMs + 500L).coerceIn(-10_000L, 10_000L)
                    repository.setOffsetMs(song, offsetMs)
                }
            }
        }

        if (!loading && originalLanguage != null && translationLanguage != null) {
            LyricsLanguageSelector(
                original = originalLanguage,
                alternate = translationLanguage,
                selected = displayedDocument?.language ?: originalLanguage,
                accent = accent,
                modifier = Modifier.padding(start = 24.dp, top = 4.dp, bottom = 4.dp)
            ) { language ->
                selectedLanguage = language
                repository.setPreferredLanguage(song, language)
                follow = true
            }
        }

        if (loading) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(color = accent, modifier = Modifier.size(30.dp))
                    Spacer(Modifier.height(12.dp))
                    Text("Buscando letras sincronizadas…", color = Color.White.copy(alpha = 0.55f), fontSize = 13.sp)
                }
            }
        } else if (displayedDocument == null) {
            Column(
                Modifier.weight(1f).fillMaxWidth().padding(28.dp),
                verticalArrangement = Arrangement.Center
            ) {
                Text(
                    "Esta canción no tiene letras disponibles",
                    color = Color.White,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    error ?: "Busca automáticamente en LRCLIB, KuGou, SimpMusic o Lyrics.ovh, o elige un archivo local.",
                    color = Color.White.copy(alpha = 0.58f),
                    fontSize = 14.sp
                )
                Spacer(Modifier.height(16.dp))
                Button(
                    onClick = { providerSheetOpen = true },
                    colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = Color.Black),
                    shape = CircleShape
                ) {
                    Icon(Icons.Rounded.Search, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Buscar en proveedores online", fontWeight = FontWeight.SemiBold)
                }
                Spacer(Modifier.height(6.dp))
                TextButton(onClick = { pickerSong = song; picker.launch(arrayOf("*/*")) }) {
                    Icon(Icons.Rounded.FolderOpen, null, tint = accent, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Elegir archivo", color = accent)
                }
            }
        } else {
            val lyrics = displayedDocument
            val edgeFadeBrush = remember {
                Brush.verticalGradient(
                    0f to Color.Transparent,
                    0.09f to Color.Black,
                    0.88f to Color.Black,
                    1f to Color.Transparent
                )
            }
            LazyColumn(
                state = list,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                    .drawWithContent {
                        drawContent()
                        drawRect(brush = edgeFadeBrush, blendMode = BlendMode.DstIn)
                    },
                contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 36.dp, bottom = 150.dp)
            ) {
                itemsIndexed(lyrics.lines, key = { index, _ -> index }) { index, line ->
                    AnimatedVisibility(
                        visible = !selectionMode && activeBreak?.nextLineIndex == index,
                        enter = fadeIn(tween(600)) + expandVertically(tween(550)),
                        exit = fadeOut(tween(600)) + shrinkVertically(tween(550))
                    ) {
                        lyrics.instrumentalBreaks.firstOrNull { it.nextLineIndex == index }?.let { pause ->
                            InstrumentalDots(pause, effectiveClock, accent)
                        }
                    }
                    val isSelected = index in selectedIndices
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            .then(
                                if (selectionMode && isSelected) {
                                    Modifier.clip(RoundedCornerShape(14.dp))
                                        .background(accent.copy(alpha = 0.16f))
                                        .padding(horizontal = 10.dp)
                                } else Modifier
                            ),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (selectionMode) {
                            Box(
                                Modifier.padding(end = 12.dp)
                                    .size(22.dp)
                                    .clip(CircleShape)
                                    .background(if (isSelected) accent else Color.White.copy(alpha = 0.12f)),
                                contentAlignment = Alignment.Center
                            ) {
                                if (isSelected) {
                                    Icon(Icons.Rounded.Check, null, tint = Color.Black, modifier = Modifier.size(14.dp))
                                }
                            }
                        }
                        Box(Modifier.weight(1f)) {
                            LyricLineText(
                                line = line,
                                active = !selectionMode && index == activeIndex,
                                past = !selectionMode && activeIndex > index,
                                distance = if (activeIndex < 0 || !lyrics.synchronized) 0 else abs(index - activeIndex),
                                isScrolling = dragging || !follow,
                                isSynchronized = lyrics.synchronized,
                                selectionMode = selectionMode,
                                isSelected = isSelected,
                                clock = effectiveClock,
                                isPlaying = isPlaying,
                                accent = accent,
                                onClick = {
                                    if (selectionMode) {
                                        selectedIndices = if (index in selectedIndices) {
                                            selectedIndices - index
                                        } else if (selectedIndices.size < 5) {
                                            selectedIndices + index
                                        } else selectedIndices
                                    } else {
                                        line.startMs?.let {
                                            follow = true
                                            onSeek((it - offsetMs).coerceAtLeast(0L))
                                        }
                                    }
                                }
                            )
                        }
                    }
                }
            }
            if (!follow && lyrics.synchronized && !selectionMode) {
                TextButton(onClick = { follow = true }, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                    Text("Seguir la canción", color = accent)
                }
            }
            if (error != null) {
                Text(error!!, color = accent, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 24.dp))
            }
        }

        // Bottom bar: Share action in selection mode, or mini playback controls
        AnimatedVisibility(visible = selectionMode && displayedDocument != null) {
            Row(
                Modifier.fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(Color.White.copy(alpha = 0.08f))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TextButton(onClick = {
                    selectionMode = false
                    selectedIndices = emptySet()
                }) {
                    Text("Cancelar", color = Color.White.copy(alpha = 0.75f))
                }
                Spacer(Modifier.weight(1f))
                Button(
                    enabled = selectedIndices.isNotEmpty() && !sharingCard,
                    onClick = {
                        val picked = selectedIndices.sorted().mapNotNull { displayedDocument?.lines?.getOrNull(it)?.text }
                        scope.launch {
                            sharingCard = true
                            try {
                                LyricsShareCard.share(context, song, picked, accent.toArgb())
                                selectionMode = false
                                selectedIndices = emptySet()
                            } catch (_: Exception) {
                                error = "No se pudo generar la tarjeta de letra"
                            } finally {
                                sharingCard = false
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = Color.Black),
                    shape = CircleShape
                ) {
                    if (sharingCard) {
                        CircularProgressIndicator(color = Color.Black, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                    } else {
                        Icon(Icons.Rounded.Share, null, modifier = Modifier.size(16.dp))
                    }
                    Spacer(Modifier.width(6.dp))
                    Text("Compartir tarjeta (${selectedIndices.size})", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                }
            }
        }

        if (!selectionMode) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f).clickable(onClickLabel = "Volver al reproductor", onClick = onClose).padding(vertical = 8.dp)) {
                    Text(song.title, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(song.artist, color = Color.White.copy(alpha = 0.5f), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                IconButton(onClick = onPrevious) { Icon(Icons.Rounded.SkipPrevious, "Anterior", tint = Color.White) }
                IconButton(onClick = onPlayPause) {
                    Icon(if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (isPlaying) "Pausar" else "Reproducir", tint = Color.White)
                }
                IconButton(onClick = onNext) { Icon(Icons.Rounded.SkipNext, "Siguiente", tint = Color.White) }
            }
        }
    }
}

@Composable
private fun OffsetChip(label: String, onClick: () -> Unit) {
    Box(
        Modifier.clip(CircleShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, color = Color.White.copy(alpha = 0.85f), fontSize = 12.sp, fontWeight = FontWeight.Medium)
    }
}

private fun formatOffset(offsetMs: Long): String {
    val sign = if (offsetMs >= 0L) "+" else "-"
    return "$sign${abs(offsetMs)} ms"
}

@androidx.annotation.OptIn(UnstableApi::class)
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LyricsProviderSearchSheet(
    song: Song,
    repository: LyricsRepository,
    accent: Color,
    onDismiss: () -> Unit,
    onApplied: (LyricsDocument) -> Unit
) {
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var query by remember(song.mediaUri) {
        mutableStateOf(
            listOf(OnlineLyricsProviders.cleanTitle(song.title), OnlineLyricsProviders.cleanArtist(song.artist))
                .filter { it.isNotBlank() }
                .joinToString(" ")
        )
    }
    var results by remember(song.mediaUri) { mutableStateOf<List<OnlineLyricsResult>>(emptyList()) }
    var searching by remember { mutableStateOf(true) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    fun runSearch(override: String?) {
        scope.launch {
            searching = true
            errorMsg = null
            try {
                val found = repository.searchOnlineProviders(song, override)
                results = found
                if (found.isEmpty()) errorMsg = "Sin resultados en LRCLIB, KuGou, SimpMusic ni Lyrics.ovh."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                errorMsg = "Error al consultar proveedores de letras."
            } finally {
                searching = false
            }
        }
    }

    LaunchedEffect(song.mediaUri) { runSearch(null) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = LocalOverlaySurface.current,
        contentColor = Color.White
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
            Text("Proveedores de letras", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(4.dp))
            Text(
                "LRCLIB · SimpMusic · KuGou · Lyrics.ovh",
                color = Color.White.copy(alpha = 0.55f),
                fontSize = 12.sp
            )
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                singleLine = true,
                placeholder = { Text("Título o artista", color = Color.White.copy(alpha = 0.4f)) },
                trailingIcon = {
                    IconButton(onClick = {
                        keyboard?.hide()
                        runSearch(query.takeIf { it.trim().length >= 2 })
                    }) {
                        Icon(Icons.Rounded.Search, "Buscar", tint = accent)
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = {
                    keyboard?.hide()
                    runSearch(query.takeIf { it.trim().length >= 2 })
                }),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = accent,
                    unfocusedBorderColor = Color.White.copy(alpha = 0.16f),
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                    cursorColor = accent
                ),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(14.dp))
            if (searching) {
                Box(Modifier.fillMaxWidth().height(180.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = accent, modifier = Modifier.size(28.dp))
                }
            } else if (results.isEmpty()) {
                Box(Modifier.fillMaxWidth().height(140.dp), contentAlignment = Alignment.Center) {
                    Text(errorMsg ?: "Sin resultados", color = Color.White.copy(alpha = 0.6f), fontSize = 13.sp)
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 380.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(results, key = { "${it.provider}:${it.id}" }) { item ->
                        Surface(
                            onClick = {
                                scope.launch {
                                    try {
                                        val doc = repository.saveOnline(song, item.lyrics, item.provider)
                                        onApplied(doc)
                                    } catch (_: Exception) {
                                        errorMsg = "No se pudo guardar esta letra."
                                    }
                                }
                            },
                            color = Color.White.copy(alpha = 0.06f),
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.08f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(Modifier.padding(12.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Box(
                                        Modifier.clip(CircleShape)
                                            .background(accent.copy(alpha = 0.18f))
                                            .padding(horizontal = 8.dp, vertical = 2.dp)
                                    ) {
                                        Text(item.provider, color = accent, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                                    }
                                    Box(
                                        Modifier.clip(CircleShape)
                                            .background(if (item.synced) Color(0xFF4CAF50).copy(alpha = 0.2f) else Color.White.copy(alpha = 0.1f))
                                            .padding(horizontal = 8.dp, vertical = 2.dp)
                                    ) {
                                        Text(
                                            if (item.synced) "Sincronizada" else "Plana",
                                            color = if (item.synced) Color(0xFFA5D6A7) else Color.White.copy(alpha = 0.7f),
                                            fontSize = 10.sp
                                        )
                                    }
                                    Spacer(Modifier.weight(1f))
                                    if (item.durationMs > 0L) {
                                        val sec = item.durationMs / 1000L
                                        Text(
                                            "%d:%02d".format(sec / 60, sec % 60),
                                            color = Color.White.copy(alpha = 0.5f),
                                            fontSize = 11.sp
                                        )
                                    }
                                }
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    item.title.ifBlank { song.title },
                                    color = Color.White,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    listOf(item.artist, item.album).filter { it.isNotBlank() }.joinToString(" · ").ifBlank { song.artist },
                                    color = Color.White.copy(alpha = 0.6f),
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LyricsLanguageSelector(
    original: LyricsLanguage,
    alternate: LyricsLanguage,
    selected: LyricsLanguage,
    accent: Color,
    modifier: Modifier = Modifier,
    onSelect: (LyricsLanguage) -> Unit
) {
    Row(
        modifier.selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        for (language in listOf(original, alternate)) {
            val active = language == selected
            Box(
                Modifier.clip(CircleShape)
                    .background(if (active) accent.copy(alpha = .2f) else Color.White.copy(alpha = .08f))
                    .selectable(selected = active, role = Role.Tab, onClick = { onSelect(language) })
                    .heightIn(min = 40.dp)
                    .padding(horizontal = 16.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    language.label,
                    color = if (active) accent else Color.White.copy(alpha = .75f),
                    fontSize = 13.sp,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium
                )
            }
        }
    }
}

@Composable
private fun LyricLineText(
    line: LyricLine,
    active: Boolean,
    past: Boolean,
    distance: Int,
    isScrolling: Boolean,
    isSynchronized: Boolean,
    selectionMode: Boolean,
    isSelected: Boolean,
    clock: State<Long>,
    isPlaying: Boolean,
    accent: Color,
    onClick: () -> Unit
) {
    var layout by remember(line) { mutableStateOf<TextLayoutResult?>(null) }
    val measurer = rememberTextMeasurer(cacheSize = 8)
    val density = LocalDensity.current
    val targetScale = when {
        selectionMode -> 1f
        active -> 1.045f
        !isSynchronized -> 1f
        else -> 0.955f
    }
    val lineScale by animateFloatAsState(
        targetValue = targetScale,
        animationSpec = spring(dampingRatio = 0.78f, stiffness = 300f),
        label = "lyricLineScale"
    )
    val targetBlur = when {
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S -> 0.dp
        selectionMode || isScrolling || !isSynchronized || active -> 0.dp
        distance == 1 -> 1.2.dp
        else -> 2.2.dp
    }
    val lineBlur by animateDpAsState(
        targetValue = targetBlur,
        animationSpec = tween(260),
        label = "lyricLineBlur"
    )
    val glowMasks = remember(line, active, layout?.size, layout?.layoutInput?.constraints, measurer, density, accent) {
        val original = layout
        if (!active || original == null) emptyList() else line.segments.mapNotNull { segment ->
            val range = LyricEffects.heldRange(line, segment) ?: return@mapNotNull null
            val text = buildAnnotatedString {
                append(line.text)
                addStyle(SpanStyle(color = Color.Transparent), 0, length)
                addStyle(
                    SpanStyle(
                        color = Color.White.copy(alpha = 0.20f),
                        shadow = Shadow(accent.copy(alpha = 0.45f), Offset.Zero, with(density) { 5.dp.toPx() })
                    ),
                    range.first,
                    range.last + 1
                )
            }
            segment to measurer.measure(
                text = text,
                style = original.layoutInput.style.copy(color = Color.Transparent, shadow = null),
                constraints = original.layoutInput.constraints,
                layoutDirection = original.layoutInput.layoutDirection
            )
        }
    }
    val baseColor by animateColorAsState(
        when {
            selectionMode && isSelected -> Color.White
            selectionMode -> Color.White.copy(alpha = 0.58f)
            active && line.segments.isEmpty() -> Color.White
            active -> Color.White.copy(alpha = 0.30f)
            past -> Color.White.copy(alpha = 0.44f)
            else -> Color.White.copy(alpha = 0.28f)
        },
        tween(250),
        label = "lyricLineColor"
    )
    val textStyle = androidx.compose.ui.text.TextStyle(
        shadow = if (!selectionMode && active && line.segments.isEmpty()) {
            Shadow(accent.copy(alpha = 0.38f), Offset.Zero, blurRadius = with(density) { 8.dp.toPx() })
        } else null
    )
    Text(
        text = line.text,
        color = baseColor,
        style = textStyle,
        fontSize = if (selectionMode) 22.sp else 28.sp,
        lineHeight = if (selectionMode) 30.sp else 38.sp,
        fontWeight = FontWeight.Bold,
        onTextLayout = { layout = it },
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                scaleX = lineScale
                scaleY = lineScale
                transformOrigin = TransformOrigin(0f, 0.5f)
            }
            .then(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && lineBlur > 0.1.dp) Modifier.blur(lineBlur) else Modifier)
            .clickable(enabled = selectionMode || line.startMs != null, onClick = onClick)
            .padding(vertical = if (selectionMode) 12.dp else 18.dp)
            .drawWithContent {
                drawContent()
                val measured = layout
                if (active && line.segments.isNotEmpty() && measured != null) {
                    val time = clock.value
                    val path = Path()
                    line.segments.forEach { segment ->
                        val duration = (segment.endMs - segment.startMs).coerceAtLeast(1)
                        val sustained = duration >= 900
                        val revealDuration = if (sustained) minOf(duration, 650L) else duration
                        val fraction = ((time - segment.startMs).toFloat() / revealDuration).coerceIn(0f, 1f)
                        val chars = (segment.until - segment.from) * fraction
                        for (index in segment.from until segment.until) {
                            val fill = (chars - (index - segment.from)).coerceIn(0f, 1f)
                            if (fill > 0) {
                                val bounds = measured.getBoundingBox(index)
                                val rtl = measured.getBidiRunDirection(index) == ResolvedTextDirection.Rtl
                                path.addRect(if (rtl) bounds.copy(left = bounds.right - bounds.width * fill) else bounds.copy(right = bounds.left + bounds.width * fill))
                            }
                        }
                    }
                    clipPath(path) { drawText(measured, color = Color.White) }
                    if (isPlaying) glowMasks.forEach { (segment, mask) ->
                        val strength = LyricEffects.heldGlow(segment, time)
                        if (strength > 0) {
                            drawText(mask, alpha = strength)
                        }
                    }
                }
            }
    )
}
