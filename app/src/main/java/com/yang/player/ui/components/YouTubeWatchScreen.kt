package com.yang.player.ui.components

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import coil.compose.AsyncImage
import com.yang.player.data.ThemeMode
import com.yang.player.model.Song
import com.yang.player.online.cleanDownloadArtist
import com.yang.player.online.YouTubePreferences
import com.yang.player.online.YouTubeSearchQueue
import com.yang.player.ui.theme.ArtworkPalette
import com.yang.player.ui.theme.BackgroundDark
import com.yang.player.ui.theme.LocalArtworkAccent
import com.yang.player.ui.theme.LocalOverlaySurface
import com.yang.player.ui.theme.TextMuted
import com.yang.player.ui.theme.TextWhite
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.roundToInt

internal data class YouTubeVideoActions(
    val preferences: YouTubePreferences,
    val onSave: (Song) -> Unit,
    val onChannel: (Song) -> Unit,
    val onFeedback: (Song, Boolean) -> Unit,
    val onAutoplay: (Boolean) -> Unit,
    val onSpeed: (Float) -> Unit,
    val onAudioOnly: () -> Unit,
    val onPictureInPicture: (() -> Unit)?
)

@Composable
internal fun YouTubeVideoPlayer(
    state: YouTubeVideoState,
    song: Song,
    queue: List<Song>,
    nextSong: Song?,
    playing: Boolean,
    position: StateFlow<Long>?,
    initialPositionMs: Long,
    durationMs: Long,
    palette: ArtworkPalette,
    themeMode: ThemeMode,
    actions: YouTubeVideoActions,
    pictureInPicture: Boolean,
    onDismiss: () -> Unit,
    loadRelated: suspend (Song) -> List<Song>,
    onPlaySuggested: (Song) -> Unit,
    onDownload: () -> Unit,
    onPlayPause: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onSeek: (Long) -> Unit
) {
    if (pictureInPicture) {
        YouTubeVideoSurface(state, Modifier.fillMaxSize().background(Color.Black), controlsTint = Color.Black)
        return
    }
    val accent = LocalArtworkAccent.current
    var expanded by rememberSaveable { mutableStateOf(false) }
    var qualityOpen by remember(state) { mutableStateOf(false) }
    var commentsOpen by rememberSaveable(song.id) { mutableStateOf(false) }
    var playbackOptions by remember { mutableStateOf<VideoOptionsPage?>(null) }
    val onBack = {
        when {
            playbackOptions != null -> playbackOptions = null
            qualityOpen -> qualityOpen = false
            expanded -> expanded = false
            commentsOpen -> commentsOpen = false
            else -> onDismiss()
        }
    }

    BackHandler(onBack = onBack)
    VideoSystemBars(expanded)
    val view = LocalView.current
    DisposableEffect(view) {
        val keepScreenOn = view.keepScreenOn
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = keepScreenOn }
    }
    val density = LocalDensity.current
    val dismissDistance = with(density) { 96.dp.toPx() }
    val minimumFlingDistance = with(density) { 24.dp.toPx() }
    val dismissVelocity = with(density) { 850.dp.toPx() }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    var dragging by remember { mutableStateOf(false) }
    val slideOffset by animateFloatAsState(dragOffset, if (dragging) snap() else spring(), label = "videoDismiss")
    val dragState = rememberDraggableState { delta -> dragOffset = (dragOffset + delta).coerceAtLeast(0f) }
    val swipeToDismiss = Modifier.draggable(
        state = dragState,
        orientation = Orientation.Vertical,
        enabled = !qualityOpen && !expanded,
        onDragStarted = { dragging = true },
        onDragStopped = { velocity ->
            val shouldDismiss = dragOffset >= dismissDistance ||
                (dragOffset >= minimumFlingDistance && velocity >= dismissVelocity)
            dragging = false
            dragOffset = 0f
            if (shouldDismiss) onDismiss()
        }
    )

    val dynamic = themeMode == ThemeMode.DYNAMIC
    val videoTint = if (dynamic) lerp(Color.Black, palette.accentColor, .24f) else Color.Black
    val surfaceBg = when {
        dynamic -> videoTint
        expanded || themeMode == ThemeMode.OLED_BLACK -> Color.Black
        else -> Color(0xFF0F0F12)
    }

    // Claim touches across the screen so gaps cannot activate the library beneath it.
    Box(Modifier.fillMaxSize().pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) awaitPointerEvent()
        }
    }) {
        Box(
            Modifier
                .fillMaxSize()
                .offset { IntOffset(0, slideOffset.roundToInt()) }
                .background(surfaceBg)
        ) {
            if (dynamic && !expanded) {
                ArtworkBlurBackdrop(palette, themeMode, accent, Modifier.matchParentSize(), dim = .31f)
            }
            YouTubeWatchScreen(
                state = state,
                song = song,
                queue = queue,
                nextSong = nextSong,
                expanded = expanded,
                videoTint = videoTint,
                actions = actions,
                playing = playing,
                position = position,
                initialPositionMs = initialPositionMs,
                durationMs = durationMs,
                commentsOpen = commentsOpen,
                onCommentsChange = { commentsOpen = it },
                onBack = onBack,
                onExpand = { expanded = !expanded },
                onQuality = { qualityOpen = true },
                onOptions = { playbackOptions = VideoOptionsPage.MAIN },
                onDownload = onDownload,
                swipeToDismiss = swipeToDismiss,
                loadRelated = loadRelated,
                onPlaySuggested = onPlaySuggested,
                onPlayPause = onPlayPause,
                onPrevious = onPrevious,
                onNext = onNext,
                onSeek = onSeek
            )
            if (qualityOpen) {
                VideoQualityPanel(state, palette, themeMode, accent) { qualityOpen = false }
            }
        }
        Spacer(
            Modifier.align(Alignment.TopCenter).fillMaxWidth()
                .windowInsetsTopHeight(WindowInsets.statusBars)
                .background(Color.Black)
        )
        playbackOptions?.let { page ->
            VideoOptionsDialog(
                page = page, state = state, accent = accent, actions = actions,
                onNavigate = { playbackOptions = it }, onSeek = onSeek
            )
        }
    }
}

@Composable
private fun VideoSystemBars(expanded: Boolean) {
    val view = LocalView.current
    val window = (view.context as? Activity)?.window ?: return
    if (!expanded) return
    DisposableEffect(window) {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        val bars = WindowInsetsCompat.Type.systemBars()
        val previousBehavior = controller.systemBarsBehavior
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(bars)
        onDispose {
            controller.show(bars)
            controller.systemBarsBehavior = previousBehavior
        }
    }
}

@Composable
private fun YouTubeWatchScreen(
    state: YouTubeVideoState,
    song: Song,
    queue: List<Song>,
    nextSong: Song?,
    expanded: Boolean,
    videoTint: Color,
    actions: YouTubeVideoActions,
    playing: Boolean,
    position: StateFlow<Long>?,
    initialPositionMs: Long,
    durationMs: Long,
    commentsOpen: Boolean,
    onCommentsChange: (Boolean) -> Unit,
    onBack: () -> Unit,
    onExpand: () -> Unit,
    onQuality: () -> Unit,
    onOptions: () -> Unit,
    onDownload: () -> Unit,
    swipeToDismiss: Modifier,
    loadRelated: suspend (Song) -> List<Song>,
    onPlaySuggested: (Song) -> Unit,
    onPlayPause: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onSeek: (Long) -> Unit
) {
    val accent = LocalArtworkAccent.current
    var controlsVisible by remember(state, expanded) { mutableStateOf(true) }
    var seeking by remember(state, expanded) { mutableStateOf(false) }
    var interaction by remember(state, expanded) { mutableIntStateOf(0) }
    LaunchedEffect(playing) { if (!playing) controlsVisible = true }
    LaunchedEffect(playing, controlsVisible, seeking, interaction) {
        if (playing && controlsVisible && !seeking) {
            delay(3_200)
            controlsVisible = false
        }
    }
    val comments = rememberVideoComments(song.mediaUri, commentsOpen)
    var related by remember(song.mediaUri) { mutableStateOf(emptyList<Song>()) }
    var relatedLoading by remember(song.mediaUri) { mutableStateOf(true) }
    var relatedFailed by remember(song.mediaUri) { mutableStateOf(false) }
    var relatedRequest by remember(song.mediaUri) { mutableIntStateOf(0) }
    val latestLoader by rememberUpdatedState(loadRelated)
    LaunchedEffect(song.mediaUri, relatedRequest) {
        relatedLoading = true
        relatedFailed = false
        try {
            related = latestLoader(song)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            relatedFailed = true
        } finally {
            relatedLoading = false
        }
    }
    val suggestions = remember(song.mediaUri, nextSong, related, queue, actions.preferences) {
        val available = (if (related.isEmpty()) queue.filter { it.isOnline }.take(20) else related).filter(actions.preferences::allows)
        val candidates = if (song.durationMs in 1L until 480_000L) YouTubeSearchQueue.select(song, available) else available
        (listOfNotNull(nextSong?.takeIf { it.isOnline }) + candidates)
            .filter { it.mediaUri != song.mediaUri }.distinctBy { it.id }
    }
    val suggestionsScroll = key(song.id) { rememberLazyListState() }
    val commentsScroll = key(song.id) { rememberLazyListState() }
    val channelName = remember(song.artist) { cleanDownloadArtist(song.artist).ifBlank { song.artist } }
    val currentPosMs = position?.collectAsState()?.value ?: initialPositionMs
    val latestSeek by rememberUpdatedState(onSeek)
    val latestPosition by rememberUpdatedState(currentPosMs)
    var seekHint by remember { mutableStateOf<String?>(null) }
    fun jumpBy(delta: Long) {
        val target = (latestPosition + delta).coerceIn(0L, durationMs.coerceAtLeast(0L))
        latestSeek(target)
        controlsVisible = true
        interaction++
        seekHint = if (delta < 0L) "−10 s" else "+10 s"
    }
    LaunchedEffect(seekHint, interaction) {
        if (seekHint != null) { delay(650); seekHint = null }
    }

    // Edge-to-edge stable 16:9 YouTube-style video player frame
    val videoFrame: @Composable (Modifier) -> Unit = { frameModifier ->
        Box(frameModifier.background(videoTint)) {
            YouTubeVideoSurface(state, Modifier.matchParentSize(), controlsTint = videoTint)

            // Tap layer + swipe-to-dismiss in portrait
            Box(
                Modifier
                    .matchParentSize()
                    .then(swipeToDismiss)
                    .pointerInput(durationMs) {
                        detectTapGestures(
                            onTap = { controlsVisible = !controlsVisible },
                            onDoubleTap = { offset -> jumpBy(if (offset.x < size.width / 2f) -10_000L else 10_000L) }
                        )
                    }
                    .semantics {
                        onClick(if (controlsVisible) "Ocultar controles" else "Mostrar controles") {
                            controlsVisible = !controlsVisible
                            true
                        }
                        customActions = listOf(
                            CustomAccessibilityAction("Retroceder 10 segundos") { jumpBy(-10_000L); true },
                            CustomAccessibilityAction("Avanzar 10 segundos") { jumpBy(10_000L); true }
                        )
                    }
            )

            // Sleek YouTube-style overlay controls
            AnimatedVisibility(
                visible = controlsVisible,
                modifier = Modifier.matchParentSize(),
                enter = fadeIn(),
                exit = fadeOut()
            ) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(videoTint.copy(alpha = .42f))
                        .then(if (expanded) Modifier.safeDrawingPadding() else Modifier)
                ) {
                    // Top bar: minimize/back on left, quality settings on right
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .background(Brush.verticalGradient(listOf(videoTint.copy(alpha = .65f), Color.Transparent)))
                            .padding(horizontal = if (expanded) 16.dp else 6.dp, vertical = if (expanded) 8.dp else 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = onBack, modifier = Modifier.size(40.dp)) {
                            Icon(
                                imageVector = if (expanded) Icons.AutoMirrored.Rounded.ArrowBack else Icons.Rounded.KeyboardArrowDown,
                                contentDescription = if (expanded) "Salir de pantalla completa" else "Minimizar",
                                tint = Color.White,
                                modifier = Modifier.size(26.dp)
                            )
                        }
                        if (expanded) {
                            Text(
                                text = song.title,
                                color = Color.White,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f).padding(horizontal = 10.dp)
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (state.qualities.isNotEmpty()) {
                                Row(
                                    modifier = Modifier.clip(CircleShape).clickable { interaction++; onQuality() }
                                        .padding(horizontal = 6.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    state.quality?.let { q ->
                                        Text("${q.resolution}p", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                    }
                                    Icon(Icons.Rounded.Settings, contentDescription = "Calidad de video", tint = Color.White, modifier = Modifier.size(20.dp))
                                }
                            }
                            IconButton(onClick = { interaction++; onOptions() }, modifier = Modifier.size(40.dp)) {
                                Icon(Icons.Rounded.MoreVert, "Opciones de video", tint = Color.White)
                            }
                        }
                    }

                    // Center transport controls (clean, lightweight)
                    Row(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalArrangement = Arrangement.spacedBy(28.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(
                            onClick = { interaction++; onPrevious() },
                            modifier = Modifier.size(44.dp)
                        ) {
                            Icon(Icons.Rounded.SkipPrevious, contentDescription = "Anterior", tint = Color.White, modifier = Modifier.size(30.dp))
                        }
                        Box(
                            modifier = Modifier
                                .size(56.dp)
                                .clip(CircleShape)
                                .background(videoTint.copy(alpha = .52f))
                                .clickable { interaction++; onPlayPause() },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = if (playing) "Pausar" else "Reproducir",
                                tint = Color.White,
                                modifier = Modifier.size(34.dp)
                            )
                        }
                        IconButton(
                            onClick = { interaction++; onNext() },
                            modifier = Modifier.size(44.dp)
                        ) {
                            Icon(Icons.Rounded.SkipNext, contentDescription = "Siguiente", tint = Color.White, modifier = Modifier.size(30.dp))
                        }
                    }

                    // Bottom bar: timestamp + fullscreen button + razor-thin scrubber
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .background(Brush.verticalGradient(listOf(Color.Transparent, videoTint.copy(alpha = .82f))))
                            .padding(horizontal = if (expanded) 20.dp else 12.dp)
                            .padding(bottom = if (expanded) 10.dp else 4.dp)
                    ) {
                        key(state) {
                            VideoTimeline(
                                position = position,
                                fallbackMs = initialPositionMs,
                                durationMs = durationMs,
                                accent = accent,
                                expanded = expanded,
                                onExpand = { interaction++; onExpand() },
                                onSeek = onSeek,
                                onSeeking = { seeking = it; interaction++ }
                            )
                        }
                    }
                }
            }

            seekHint?.let { label ->
                Text(label, color = Color.White, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.align(if (label.startsWith("−")) Alignment.CenterStart else Alignment.CenterEnd)
                        .padding(horizontal = 20.dp).clip(CircleShape).background(videoTint.copy(alpha = .8f)).padding(12.dp))
            }
            // Subtle bottom progress line when controls are hidden (classic YouTube look)
            if (!controlsVisible && durationMs > 0L) {
                val fraction = (currentPosMs.toFloat() / durationMs).coerceIn(0f, 1f)
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .height(2.dp)
                        .background(Color.White.copy(alpha = .22f))
                ) {
                    Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().background(accent))
                }
            }

            if (expanded && state.error != null) {
                Box(Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(bottom = 78.dp)) {
                    VideoFeedStatus(state.error, accent, action = "Reintentar", onAction = state::retry)
                }
            }
        }
    }

    if (expanded) {
        videoFrame(Modifier.fillMaxSize())
        return
    }

    BoxWithConstraints(Modifier.fillMaxSize().statusBarsPadding()) {
        val sideBySide = maxWidth > maxHeight * 1.27f

        val infoAndFeed: @Composable () -> Unit = {
            Column(
                modifier = Modifier.fillMaxSize()
            ) {
                if (commentsOpen) {
                    // YouTube-style Comments panel below the pinned video
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Comentarios",
                            color = TextWhite,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f)
                        )
                        if (comments.comments.isNotEmpty()) {
                            Text(
                                text = "${comments.comments.size}+",
                                color = TextMuted,
                                fontSize = 13.sp,
                                modifier = Modifier.padding(end = 8.dp)
                            )
                        }
                        IconButton(onClick = { onCommentsChange(false) }, modifier = Modifier.size(36.dp)) {
                            Icon(Icons.Rounded.Close, contentDescription = "Cerrar comentarios", tint = TextWhite, modifier = Modifier.size(20.dp))
                        }
                    }
                    HorizontalDivider(color = Color.White.copy(alpha = .08f), thickness = 0.5.dp)
                    LazyColumn(
                        state = commentsScroll,
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        videoComments(comments, accent)
                    }
                } else {
                    LazyColumn(
                        state = suggestionsScroll,
                        modifier = Modifier.fillMaxWidth().weight(1f).navigationBarsPadding(),
                        contentPadding = PaddingValues(bottom = 24.dp)
                    ) {
                        // Error or quality adjustment notice
                        if (state.error != null) {
                            item(key = "video_error") {
                                Box(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                                    VideoFeedStatus(state.error, accent, action = "Reintentar", onAction = state::retry)
                                }
                            }
                        } else if (state.notice != null) {
                            item(key = "video_notice") {
                                Text(
                                    text = state.notice!!,
                                    color = accent,
                                    fontSize = 12.sp,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                                )
                            }
                        }

                        // Video Title + Channel Row (clean YouTube typography)
                        item(key = "video_header") {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp)
                                    .padding(top = 14.dp, bottom = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text(
                                    text = song.title,
                                    color = TextWhite,
                                    fontSize = 18.sp,
                                    lineHeight = 23.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                                        .clickable(role = Role.Button) { actions.onChannel(song) },
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(32.dp)
                                            .clip(CircleShape)
                                            .background(accent.copy(alpha = .18f)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = channelName.take(1).uppercase().ifEmpty { "•" },
                                            color = accent,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                    Text(
                                        text = channelName,
                                        color = TextWhite.copy(alpha = .92f),
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }

                        // Horizontal YouTube-style Action Pills
                        item(key = "video_actions") {
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 16.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)
                            ) {
                                item {
                                    WatchActionChip(
                                        icon = Icons.Rounded.Download,
                                        label = "Descargar",
                                        accent = accent,
                                        highlighted = true,
                                        onClick = onDownload
                                    )
                                }
                                if (state.qualities.isNotEmpty()) {
                                    item {
                                        WatchActionChip(
                                            icon = Icons.Rounded.Tune,
                                            label = state.quality?.label ?: "Calidad",
                                            accent = accent,
                                            onClick = onQuality
                                        )
                                    }
                                }
                                item {
                                    WatchActionChip(
                                        icon = Icons.Rounded.BookmarkBorder,
                                        label = if (actions.preferences.watchLater.any { it.id == song.id }) "Guardado" else "Ver más tarde",
                                        accent = accent,
                                        onClick = { actions.onSave(song) }
                                    )
                                }
                                item { WatchActionChip(Icons.Rounded.MoreHoriz, "Opciones de video", accent, onClick = onOptions) }
                                item { WatchActionChip(Icons.Rounded.Fullscreen, "Pantalla completa", accent, onClick = onExpand) }
                            }
                        }

                        // Compact YouTube-style Comments Preview Card
                        item(key = "comments_preview") {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp)
                                    .padding(bottom = 14.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(Color.White.copy(alpha = .075f))
                                    .clickable { onCommentsChange(true) }
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = "Comentarios",
                                        color = TextWhite,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Spacer(Modifier.weight(1f))
                                    Icon(
                                        imageVector = Icons.Rounded.UnfoldMore,
                                        contentDescription = null,
                                        tint = TextMuted,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                                Text(
                                    text = comments.comments.firstOrNull()?.text ?: "Toca para leer los comentarios del video",
                                    color = TextMuted,
                                    fontSize = 12.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        // Suggestions section label
                        item(key = "suggestions_title") {
                            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("A continuación", color = TextWhite, fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                                Text("Reproducción automática", color = TextMuted, fontSize = 11.sp)
                                Spacer(Modifier.width(8.dp))
                                Switch(checked = actions.preferences.autoplay, onCheckedChange = actions.onAutoplay,
                                    colors = SwitchDefaults.colors(checkedTrackColor = accent, checkedThumbColor = BackgroundDark))
                            }
                        }

                        // Clean YouTube-style Suggestions List
                        items(suggestions, key = { it.id }) { suggestion ->
                            SuggestedVideoRow(
                                song = suggestion,
                                isNext = suggestion.id == nextSong?.id,
                                accent = accent,
                                onClick = { onPlaySuggested(suggestion) },
                                actions = {
                                    YouTubeItemMenu(suggestion, actions.preferences.watchLater.any { it.id == suggestion.id },
                                        actions.onSave, actions.onFeedback)
                                }
                            )
                        }

                        item(key = "suggestions_status") {
                            Box(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                                when {
                                    relatedLoading -> VideoFeedStatus("Buscando videos relacionados…", accent, loading = true)
                                    relatedFailed -> VideoFeedStatus("No se pudieron cargar los videos relacionados.", accent, action = "Reintentar") { relatedRequest++ }
                                    suggestions.isEmpty() -> VideoFeedStatus("No hay sugerencias para este video.", accent)
                                }
                            }
                        }
                    }
                }
            }
        }

        if (sideBySide) {
            Row(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1.45f).fillMaxHeight().background(videoTint), contentAlignment = Alignment.Center) {
                    videoFrame(Modifier.fillMaxWidth().aspectRatio(16f / 9f))
                }
                Box(Modifier.weight(1f).fillMaxHeight()) { infoAndFeed() }
            }
        } else {
            Column(Modifier.fillMaxSize()) {
                // Fixed, rock-solid edge-to-edge 16:9 player (never jumps size!)
                videoFrame(Modifier.fillMaxWidth().aspectRatio(16f / 9f))
                Box(Modifier.weight(1f).fillMaxWidth()) { infoAndFeed() }
            }
        }
    }
}

@Composable
private fun WatchActionChip(
    icon: ImageVector,
    label: String,
    accent: Color,
    highlighted: Boolean = false,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(if (highlighted) accent.copy(alpha = .18f) else Color.White.copy(alpha = .09f))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (highlighted) accent else TextWhite,
            modifier = Modifier.size(17.dp)
        )
        Text(
            text = label,
            color = if (highlighted) accent else TextWhite,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1
        )
    }
}

@Composable
private fun SuggestedVideoRow(song: Song, isNext: Boolean, accent: Color, onClick: () -> Unit, actions: @Composable () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 7.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top
    ) {
        Box(
            modifier = Modifier
                .size(width = 136.dp, height = 76.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(Color.White.copy(alpha = .06f))
        ) {
            Icon(
                imageVector = Icons.Rounded.PlayArrow,
                contentDescription = null,
                tint = Color.White.copy(alpha = .25f),
                modifier = Modifier.align(Alignment.Center).size(26.dp)
            )
            AsyncImage(
                model = song.artworkUri,
                contentDescription = null,
                modifier = Modifier.matchParentSize(),
                contentScale = ContentScale.Crop
            )
            if (song.durationMs > 0) {
                Text(
                    text = song.formattedDuration,
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(5.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(Color.Black.copy(alpha = .82f))
                        .padding(horizontal = 5.dp, vertical = 1.dp)
                )
            }
        }
        Column(
            modifier = Modifier.weight(1f).padding(top = 1.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            if (isNext) {
                Text(
                    text = "Siguiente en cola",
                    color = accent,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
            Text(
                text = song.title,
                color = TextWhite,
                fontSize = 14.sp,
                lineHeight = 18.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = song.artist,
                color = TextMuted,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        actions()
    }
}

@Composable
internal fun VideoFeedStatus(
    label: String?,
    accent: Color,
    loading: Boolean = false,
    action: String? = null,
    onAction: () -> Unit = {}
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (loading) CircularProgressIndicator(Modifier.size(18.dp), color = accent, strokeWidth = 2.dp)
        if (label != null) Text(label, Modifier.weight(1f), color = Color.White.copy(alpha = .77f), style = MaterialTheme.typography.bodySmall)
        if (action != null) TextButton(onClick = onAction, colors = ButtonDefaults.textButtonColors(contentColor = accent)) { Text(action) }
    }
}

private enum class VideoOptionsPage(val title: String) {
    MAIN("Opciones de video"), SPEED("Velocidad"), SUBTITLES("Subtítulos"), CHAPTERS("Capítulos")
}

private data class VideoOption(val label: String, val selected: Boolean = false, val select: () -> Unit)

@Composable
private fun VideoOptionsDialog(
    page: VideoOptionsPage,
    state: YouTubeVideoState,
    accent: Color,
    actions: YouTubeVideoActions,
    onNavigate: (VideoOptionsPage?) -> Unit,
    onSeek: (Long) -> Unit
) {
    val speeds = listOf(.5f, .75f, 1f, 1.25f, 1.5f, 1.75f, 2f)
    val entries = when (page) {
        VideoOptionsPage.MAIN -> buildList {
            add(VideoOption("Velocidad · ${speedLabel(state.speed)}") { onNavigate(VideoOptionsPage.SPEED) })
            if (state.captions.isNotEmpty()) {
                add(VideoOption("Subtítulos · ${state.caption?.label ?: "Desactivados"}") { onNavigate(VideoOptionsPage.SUBTITLES) })
            }
            if (state.chapters.isNotEmpty()) add(VideoOption("Capítulos") { onNavigate(VideoOptionsPage.CHAPTERS) })
            actions.onPictureInPicture?.let { pip ->
                add(VideoOption("Ventana flotante") { onNavigate(null); pip() })
            }
            add(VideoOption("Solo audio") { onNavigate(null); actions.onAudioOnly() })
        }
        VideoOptionsPage.SPEED -> speeds.map { speed ->
            VideoOption(speedLabel(speed), speed == state.speed) {
                state.speed = speed
                actions.onSpeed(speed)
                onNavigate(null)
            }
        }
        VideoOptionsPage.SUBTITLES -> (listOf(null) + state.captions).map { caption ->
            VideoOption(caption?.label ?: "Desactivados", state.caption == caption) {
                state.caption = caption
                onNavigate(null)
            }
        }
        VideoOptionsPage.CHAPTERS -> state.chapters.map { chapter ->
            VideoOption("${youtubeTime(chapter.positionMs)}  ${chapter.title}") { onSeek(chapter.positionMs); onNavigate(null) }
        }
    }
    val shape = RoundedCornerShape(24.dp)
    AlertDialog(
        onDismissRequest = { onNavigate(null) },
        modifier = Modifier.border(1.dp, TextWhite.copy(alpha = .10f), shape),
        containerColor = LocalOverlaySurface.current,
        tonalElevation = 0.dp,
        shape = shape,
        title = { Text(page.title, color = TextWhite) },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 340.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(entries) { option ->
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                            .background(if (option.selected) accent.copy(alpha = .14f) else Color.Transparent)
                            .clickable(role = Role.Button, onClick = option.select)
                            .heightIn(min = 46.dp).padding(horizontal = 10.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(option.label, color = if (option.selected) accent else TextWhite, modifier = Modifier.weight(1f))
                        if (option.selected) Icon(Icons.Rounded.Check, "Seleccionado", tint = accent, modifier = Modifier.size(18.dp))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onNavigate(if (page == VideoOptionsPage.MAIN) null else VideoOptionsPage.MAIN) }) {
                Text(if (page == VideoOptionsPage.MAIN) "Cerrar" else "Volver", color = accent)
            }
        }
    )
}

private fun speedLabel(speed: Float) = if (speed == 1f) "Normal" else "${speed.toString().removeSuffix(".0").replace('.', ',')}×"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VideoTimeline(
    position: StateFlow<Long>?,
    fallbackMs: Long,
    durationMs: Long,
    accent: Color,
    expanded: Boolean,
    onExpand: () -> Unit,
    onSeek: (Long) -> Unit,
    onSeeking: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val currentMs = position?.collectAsState()?.value ?: fallbackMs
    var draft by remember { mutableStateOf<Float?>(null) }
    val fraction = draft ?: if (durationMs > 0L) (currentMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    val displayMs = draft?.let { (it * durationMs).toLong() } ?: currentMs
    Column(modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = videoTime(displayMs),
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = " / ${videoTime(durationMs)}",
                    color = Color.White.copy(alpha = .68f),
                    fontSize = 12.sp
                )
            }
            IconButton(onClick = onExpand, modifier = Modifier.size(34.dp)) {
                Icon(
                    imageVector = if (expanded) Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen,
                    contentDescription = if (expanded) "Salir de pantalla completa" else "Pantalla completa",
                    tint = Color.White,
                    modifier = Modifier.size(22.dp)
                )
            }
        }
        Slider(
            value = fraction,
            enabled = durationMs > 0,
            onValueChange = {
                onSeeking(true)
                draft = it
            },
            onValueChangeFinished = {
                draft?.let { onSeek((it * durationMs).toLong()) }
                draft = null
                onSeeking(false)
            },
            modifier = Modifier.fillMaxWidth().height(26.dp),
            thumb = { Box(Modifier.size(12.dp).background(accent, CircleShape)) },
            track = {
                Box(Modifier.fillMaxWidth().height(3.dp).clip(CircleShape).background(Color.White.copy(alpha = .28f))) {
                    Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().background(accent))
                }
            }
        )
    }
}

private fun videoTime(ms: Long): String {
    val seconds = ms.coerceAtLeast(0L) / 1000L
    val hours = seconds / 3600L
    val minutes = (seconds % 3600L) / 60L
    val secs = seconds % 60L
    return if (hours > 0) "$hours:${minutes.toString().padStart(2, '0')}:${secs.toString().padStart(2, '0')}"
    else "$minutes:${secs.toString().padStart(2, '0')}"
}

@Composable
private fun VideoQualityPanel(
    state: YouTubeVideoState,
    palette: ArtworkPalette,
    themeMode: ThemeMode,
    accent: Color,
    onDismiss: () -> Unit
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        Box(
            Modifier.matchParentSize().background(Color.Black.copy(alpha = .65f))
                .clickable(indication = null, interactionSource = null, onClickLabel = "Cerrar calidad", onClick = onDismiss)
        )
        val shape = RoundedCornerShape(24.dp)
        Box(
            Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(12.dp)
                .widthIn(max = 460.dp).fillMaxWidth().heightIn(max = maxHeight * .82f)
                .clip(shape).background(BackgroundDark).border(1.dp, accent.copy(alpha = .23f), shape)
        ) {
            ArtworkBlurBackdrop(palette, themeMode, accent, Modifier.matchParentSize(), dim = .47f)
            Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Tune, contentDescription = null, tint = accent, modifier = Modifier.padding(horizontal = 8.dp))
                    Text("Calidad del video", Modifier.weight(1f), color = Color.White, style = MaterialTheme.typography.titleMedium)
                    IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, "Cerrar", tint = Color.White) }
                }
                LazyColumn(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(state.qualities) { quality ->
                        val selected = quality == state.quality
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(14.dp))
                                .background(if (selected) accent.copy(alpha = .18f) else Color.White.copy(alpha = .055f))
                                .selectable(selected, role = Role.RadioButton) { state.select(quality); onDismiss() }
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("${quality.resolution}p", Modifier.weight(1f), color = if (selected) accent else Color.White)
                            if (quality.fps > 0) {
                                Text("${quality.fps} fps", color = Color.White.copy(alpha = .73f), style = MaterialTheme.typography.labelMedium)
                            }
                            Box(Modifier.padding(start = 8.dp).size(24.dp), contentAlignment = Alignment.Center) {
                                if (selected) Icon(Icons.Rounded.Check, contentDescription = null, tint = accent)
                            }
                        }
                    }
                }
            }
        }
    }
}
