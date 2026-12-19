package com.yang.player.ui.screens

import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.FormatListBulleted
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.VolumeDown
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.media3.common.Player
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.key
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.yang.player.audio.CrossfadeStore
import com.yang.player.audio.YinConnector
import com.yang.player.audio.MusicSpectrum
import com.yang.player.audio.formatShortBits
import com.yang.player.audio.formatYinRate
import com.yang.player.ui.components.QuickAudioSheet
import com.yang.player.ui.components.YinVinylArtwork
import com.yang.player.ui.components.YinBeatAtmosphere
import com.yang.player.ui.components.PlayerBarShimmer
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.sp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import com.yang.player.model.Song
import com.yang.player.ui.components.YouTubeVideoPlayer
import com.yang.player.ui.components.YouTubeVideoState
import com.yang.player.ui.components.SongOptionsMenuModal
import com.yang.player.ui.theme.ArtworkPalette
import com.yang.player.ui.theme.BackgroundDark
import com.yang.player.ui.components.ArtworkBlurBackdrop
import com.yang.player.data.ThemeMode
import com.yang.player.ui.theme.LocalArtworkAccent
import com.yang.player.ui.components.LyricsPane
import com.yang.player.ui.components.QueuePane
import com.yang.player.ui.components.YouTubeVideoActions
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.abs
import kotlin.math.absoluteValue

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FullPlayerModal(
    song: Song?,
    queue: List<Song> = emptyList(),
    currentIndex: Int = -1,
    nextSong: Song? = null,
    previousSong: Song? = null,
    isPlaying: Boolean,
    progress: Float = 0f,
    currentPositionMs: Long = 0L,
    playbackProgress: StateFlow<Float>? = null,
    playbackPositionMs: StateFlow<Long>? = null,
    durationMs: Long,
    video: YouTubeVideoState? = null,
    videoActions: YouTubeVideoActions,
    pictureInPicture: Boolean = false,
    loadRelatedVideos: suspend (Song) -> List<Song> = { emptyList() },
    onPlaySuggestedVideo: (Song) -> Unit = {},
    onYouTubeDownload: (Song) -> Unit = {},
    isFavorite: Boolean = false,
    isShuffle: Boolean = false,
    repeatMode: Int = 0,
    onShuffle: () -> Unit = {},
    onRepeat: () -> Unit = {},
    palette: ArtworkPalette = ArtworkPalette(),
    onDismiss: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onSeek: (Long) -> Unit,
    onQueueSelect: (Int) -> Unit = {},
    onQueueMove: (Int, Int) -> Unit = { _, _ -> },
    onToggleFavorite: (Song) -> Unit = {},
    onPlayNext: (Song) -> Unit = {},
    onAddToQueue: (Song) -> Unit = {},
    onStartRadio: ((Song) -> Unit)? = null,
    cloudPlaylists: List<com.yang.player.data.CloudPlaylistSummary> = emptyList(),
    onCreateCloudPlaylist: ((String, List<Song>) -> Unit)? = null,
    onAddToCloudPlaylist: ((String, List<Song>) -> Unit)? = null,
    onOpenHiFi: () -> Unit = {},
) {
    if (song == null) return

    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var showOptionsMenu by remember { mutableStateOf(false) }
    var showAudioSheet by remember { mutableStateOf(false) }
    var showLyrics by remember { mutableStateOf(false) }
    var showQueue by remember { mutableStateOf(false) }

    val yinConnector = remember { YinConnector.get(context) }
    val yin by yinConnector.state.collectAsState()
    val yinConnected = yin.active || yin.ready
    val appearancePrefs = remember { com.yang.player.data.AppearancePreferences.get(context) }
    val appearanceConfig by appearancePrefs.config.collectAsState()
    val themeMode = appearanceConfig.themeMode
    val themeAccent = LocalArtworkAccent.current
    val beatActive = yinConnected || (appearanceConfig.beatReactiveAtmosphere && themeMode == ThemeMode.DYNAMIC)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val videoVisible = video != null
    LaunchedEffect(lifecycle, beatActive, isPlaying, showLyrics, showQueue, videoVisible) {
        if (beatActive && isPlaying && !showLyrics && !showQueue && !videoVisible) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { MusicSpectrum.observe() }
        }
    }
    if (video != null) {
        YouTubeVideoPlayer(
            state = video,
            song = song,
            queue = queue,
            nextSong = nextSong,
            playing = isPlaying,
            position = playbackPositionMs,
            initialPositionMs = currentPositionMs,
            durationMs = durationMs,
            palette = palette,
            themeMode = themeMode,
            actions = videoActions,
            pictureInPicture = pictureInPicture,
            onDismiss = onDismiss,
            loadRelated = loadRelatedVideos,
            onPlaySuggested = onPlaySuggestedVideo,
            onDownload = { onYouTubeDownload(song) },
            onPlayPause = onPlayPause,
            onPrevious = onPrevious,
            onNext = onNext,
            onSeek = onSeek
        )
        return
    }

    // Prepare stable queue and index for the pager
    val effectiveQueue = remember(queue, currentIndex, song) {
        if (queue.getOrNull(currentIndex)?.id == song.id || queue.any { it.id == song.id }) queue else listOf(song)
    }
    val effectiveIndex = remember(effectiveQueue, currentIndex, song.id) {
        if (currentIndex in effectiveQueue.indices && effectiveQueue[currentIndex].id == song.id) {
            currentIndex
        } else {
            val idx = effectiveQueue.indexOfFirst { it.id == song.id }
            if (idx >= 0) idx else 0
        }
    }

    val isLoopable = effectiveQueue.size > 1
    val loopMultiplier = 1000
    val totalPages = if (isLoopable) effectiveQueue.size * loopMultiplier else 1
    val initialPage = if (isLoopable) (loopMultiplier / 2) * effectiveQueue.size + effectiveIndex else 0

    val pagerState = rememberPagerState(
        initialPage = initialPage,
        pageCount = { totalPages }
    )

    val latestIndex by rememberUpdatedState(effectiveIndex)
    val latestQueueSelect by rememberUpdatedState(onQueueSelect)
    val latestPaneOpen by rememberUpdatedState(showQueue || showLyrics)
    val latestSongId by rememberUpdatedState(song.id)
    var artworkDrag by remember(pagerState) { mutableStateOf<DragInteraction.Start?>(null) }

    // Restored pages and programmatic scrolling cannot select a song.
    LaunchedEffect(pagerState, isLoopable, effectiveQueue.size) {
        if (!isLoopable) return@LaunchedEffect
        var startingPage = 0
        var startingIndex = 0
        var startingSong = ""
        try {
            pagerState.interactionSource.interactions.collectLatest { interaction ->
                when (interaction) {
                    is DragInteraction.Start -> {
                        startingPage = pagerState.settledPage
                        startingIndex = latestIndex
                        startingSong = latestSongId
                        artworkDrag = interaction
                    }
                    is DragInteraction.Stop -> if (artworkDrag === interaction.start) {
                        withFrameNanos { }
                        snapshotFlow { pagerState.isScrollInProgress }.first { !it }
                        val page = pagerState.settledPage
                        val selectedIndex = page % effectiveQueue.size
                        if (!latestPaneOpen && page != startingPage && latestIndex == startingIndex &&
                            latestSongId == startingSong && selectedIndex != latestIndex
                        ) {
                            latestQueueSelect(selectedIndex)
                        }
                        artworkDrag = null
                    }
                    is DragInteraction.Cancel -> if (artworkDrag === interaction.start) artworkDrag = null
                }
            }
        } finally {
            artworkDrag = null
        }
    }

    LaunchedEffect(effectiveIndex, song.id, effectiveQueue.size, artworkDrag) {
        if (!isLoopable || artworkDrag != null) return@LaunchedEffect
        snapshotFlow { pagerState.isScrollInProgress }.first { !it }
        val page = pagerState.currentPage
        var difference = effectiveIndex - page % effectiveQueue.size
        if (difference > effectiveQueue.size / 2) difference -= effectiveQueue.size
        else if (difference < -effectiveQueue.size / 2) difference += effectiveQueue.size
        if (difference == 0) return@LaunchedEffect
        val nearestPage = page + difference
        if (nearestPage !in 0 until totalPages) {
            pagerState.scrollToPage(initialPage)
        } else if (abs(difference) <= 2) {
            pagerState.animateScrollToPage(nearestPage, animationSpec = tween(260, easing = FastOutSlowInEasing))
        } else {
            pagerState.scrollToPage(nearestPage)
        }
    }

    val handleNext = onNext
    val handlePrevious = onPrevious
    val haptic = LocalHapticFeedback.current

    val mediaVolume = com.yang.player.ui.components.rememberMediaVolume()
    val modalContext = LocalContext.current
    val mixingLabel by remember(modalContext) { CrossfadeStore.get(modalContext).mixingLabel }.collectAsState()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = RectangleShape,
        containerColor = BackgroundDark,
        scrimColor = Color.Black.copy(alpha = 0.30f),
        dragHandle = null,
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) }
    ) {
        // Force white status bar & navigation bar icons inside the full-screen modal sheet
        val view = LocalView.current
        SideEffect {
            val dialogWindow = (view.parent as? DialogWindowProvider)?.window
            if (dialogWindow != null) {
                val controller = WindowCompat.getInsetsController(dialogWindow, view)
                controller.isAppearanceLightStatusBars = false
                controller.isAppearanceLightNavigationBars = false
            }
        }

        Box(modifier = Modifier.fillMaxSize()) {
            ArtworkBlurBackdrop(palette, themeMode, themeAccent, modifier = Modifier.matchParentSize())
            if (beatActive && themeMode != ThemeMode.OLED_BLACK && !showLyrics && !showQueue) {
                val beatColor = if (themeMode == ThemeMode.DYNAMIC) {
                    androidx.compose.ui.graphics.lerp(palette.topColor, palette.accentColor, .25f)
                } else themeAccent
                YinBeatAtmosphere(isPlaying, beatColor)
            }

            if (showLyrics) {
                val liveLyricsPosition = playbackPositionMs?.collectAsState()?.value ?: currentPositionMs
                LyricsPane(
                    song = song,
                    positionMs = liveLyricsPosition,
                    isPlaying = isPlaying,
                    onClose = { showLyrics = false },
                    onSeek = onSeek,
                    onPlayPause = onPlayPause,
                    onPrevious = onPrevious,
                    onNext = onNext
                )
            } else if (showQueue) {
                QueuePane(
                    queue = queue,
                    currentIndex = currentIndex,
                    isPlaying = isPlaying,
                    onClose = { showQueue = false },
                    onSelect = onQueueSelect,
                    onMove = onQueueMove,
                    onPlayPause = onPlayPause,
                    onNext = onNext
                )
            } else
            // Read the usable height AFTER system insets. Artwork must leave room for controls.
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 28.dp)
                    .padding(top = 10.dp, bottom = 14.dp),
                contentAlignment = Alignment.TopCenter
            ) {
                val scrollState = rememberScrollState()
                PlayerLayout(
                    viewportHeight = maxHeight,
                    modifier = Modifier
                        .widthIn(max = 420.dp)
                        .fillMaxWidth()
                        .verticalScroll(scrollState, enabled = scrollState.maxValue > 0),
                    handle = {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            // Top sheet grabber pill
                            Box(
                                modifier = Modifier
                                    .size(width = 36.dp, height = 5.dp)
                                    .clip(CircleShape)
                                    .background(Color.White.copy(alpha = 0.38f))
                            )
                            AnimatedVisibility(
                                visible = mixingLabel.isNotBlank(),
                                enter = fadeIn(tween(220)) + slideInVertically { -it / 2 },
                                exit = fadeOut(tween(180)) + slideOutVertically { -it / 2 }
                            ) {
                                Row(
                                    modifier = Modifier
                                        .padding(top = 8.dp)
                                        .clip(CircleShape)
                                        .background(themeAccent.copy(alpha = 0.24f))
                                        .border(1.dp, themeAccent.copy(alpha = 0.55f), CircleShape)
                                        .padding(horizontal = 12.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        Icons.Rounded.GraphicEq,
                                        contentDescription = null,
                                        tint = Color.White,
                                        modifier = Modifier.size(13.dp)
                                    )
                                    Text(
                                        text = mixingLabel,
                                        color = Color.White,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    },
                    artwork = {
                        val currentArtworkStyle = appearanceConfig.artworkStyle
                        if (isLoopable) {
                            HorizontalPager(
                                state = pagerState,
                                userScrollEnabled = !showQueue && !showLyrics,
                                key = { page -> "${effectiveQueue[page % effectiveQueue.size].id}_$page" },
                                modifier = Modifier.fillMaxSize(),
                                pageSpacing = 16.dp,
                                beyondViewportPageCount = 1
                            ) { page ->
                                val pageSong = effectiveQueue[page % effectiveQueue.size]

                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .graphicsLayer {
                                            // Observe the gesture in the layer phase, not in composition.
                                            val distance = ((pagerState.currentPage - page) + pagerState.currentPageOffsetFraction).absoluteValue
                                            val scale = 1f - (distance * 0.08f).coerceIn(0f, 0.08f)
                                            scaleX = scale
                                            scaleY = scale
                                            alpha = 1f - (distance * 0.35f).coerceIn(0f, 0.35f)
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (yinConnected && currentArtworkStyle == com.yang.player.data.ArtworkStyle.VINYL_RECORD) {
                                        YinVinylArtwork(pageSong, isPlaying && pageSong.id == song.id, palette.waveColors)
                                    } else {
                                        com.yang.player.ui.components.PlayerArtworkView(
                                            song = pageSong,
                                            isPlaying = isPlaying && pageSong.id == song.id,
                                            style = currentArtworkStyle,
                                            palette = palette
                                        )
                                    }
                                }
                            }
                        } else {
                            if (yinConnected && currentArtworkStyle == com.yang.player.data.ArtworkStyle.VINYL_RECORD) {
                                YinVinylArtwork(song, isPlaying, palette.waveColors)
                            } else {
                                com.yang.player.ui.components.PlayerArtworkView(
                                    song = song,
                                    isPlaying = isPlaying,
                                    style = currentArtworkStyle,
                                    palette = palette
                                )
                            }
                        }
                    },
                    controls = {
                    // 2. Metadata Row: Title + Artist on left, circular translucent Favorite & More buttons on right
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TrackMetadataPager(
                            effectiveQueue = effectiveQueue,
                            isLoopable = isLoopable,
                            totalPages = totalPages,
                            pagerState = pagerState,
                            modifier = Modifier.weight(1f).padding(end = 14.dp)
                        )

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            CircleGlassButton(onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onToggleFavorite(song)
                            }) {
                                Icon(
                                    imageVector = if (isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                                    contentDescription = "Favorito",
                                    tint = if (isFavorite) Color(0xFFFF2D55) else Color.White.copy(alpha = 0.90f),
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            CircleGlassButton(onClick = { showOptionsMenu = true }) {
                                Icon(
                                    imageVector = Icons.Rounded.MoreHoriz,
                                    contentDescription = "Opciones",
                                    tint = Color.White.copy(alpha = 0.90f),
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    val audioBadgeLabel = when {
                        yin.dopActive -> {
                            val dsd = if (yin.dsdRate == 5644800) "DSD128" else "DSD64"
                            "YIN · $dsd DoP"
                        }
                        yinConnected && yin.dspBypass -> {
                            val rate = formatYinRate(yin.rate)
                            if (rate.isNotBlank()) "YIN · BYPASS · $rate" else "YIN · BYPASS"
                        }
                        yinConnected -> {
                            val rate = formatYinRate(yin.rate)
                            val bits = formatShortBits(yin.encoding)
                            val fmt = listOf(bits, rate).filter { it.isNotBlank() }.joinToString("/")
                            when {
                                fmt.isNotBlank() -> "YIN · $fmt"
                                yin.activePresetName.isNotBlank() -> "YIN · ${yin.activePresetName}"
                                else -> "YIN · JamesDSP"
                            }
                        }
                        else -> song.audioQualityBadge.ifBlank { "Audio" }
                    }

                    // 3. Smooth Pill Progress Bar + Tappable Audio Chain Pill + Timestamps
                    PlayerProgressBar(
                        progress = progress,
                        currentPositionMs = currentPositionMs,
                        playbackProgress = playbackProgress,
                        playbackPositionMs = playbackPositionMs,
                        durationMs = durationMs,
                        audioBadgeLabel = audioBadgeLabel,
                        yinConnected = yinConnected,
                        onAudioBadgeClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            showAudioSheet = true
                        },
                        accentColor = palette.accentColor,
                        onSeek = onSeek
                    )

                    Spacer(modifier = Modifier.height(16.dp))

                    // 4. Playback Controls (Rewind, Play/Pause, FastForward)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        PlayerNavButton(
                            icon = Icons.Rounded.FastRewind,
                            contentDescription = "Anterior",
                            accentColor = palette.accentColor,
                            onSkip = handlePrevious,
                            onSeekStep = { step ->
                                val cur = playbackPositionMs?.value ?: currentPositionMs
                                onSeek((cur - step).coerceAtLeast(0L))
                            },
                            modifier = Modifier.size(68.dp)
                        )

                        IconButton(
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onPlayPause()
                            },
                            modifier = Modifier.size(80.dp).semantics {
                                contentDescription = if (isPlaying) "Pausar" else "Reproducir"
                            }
                        ) {
                            if (isPlaying) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(11.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(width = 11.dp, height = 38.dp)
                                            .clip(RoundedCornerShape(3.5.dp))
                                            .background(Color.White)
                                    )
                                    Box(
                                        modifier = Modifier
                                            .size(width = 11.dp, height = 38.dp)
                                            .clip(RoundedCornerShape(3.5.dp))
                                            .background(Color.White)
                                    )
                                }
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.PlayArrow,
                                    contentDescription = "Reproducir",
                                    tint = Color.White,
                                    modifier = Modifier.size(66.dp)
                                )
                            }
                        }

                        PlayerNavButton(
                            icon = Icons.Rounded.FastForward,
                            contentDescription = "Siguiente",
                            accentColor = palette.accentColor,
                            onSkip = handleNext,
                            onSeekStep = { step ->
                                val cur = playbackPositionMs?.value ?: currentPositionMs
                                onSeek((cur + step).coerceAtMost(durationMs))
                            },
                            modifier = Modifier.size(68.dp)
                        )
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    // 5. Smooth Pill Volume Slider (expands while dragging, no thumb)
                    Row(
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.VolumeDown,
                            contentDescription = "Bajar volumen",
                            tint = Color.White.copy(alpha = 0.58f),
                            modifier = Modifier.size(20.dp)
                        )

                        val volFraction = mediaVolume.fraction
                        var isVolDragging by remember { mutableStateOf(false) }
                        val volBarHeight by animateDpAsState(
                            targetValue = if (isVolDragging) 11.dp else 6.dp,
                            animationSpec = tween(160),
                            label = "volBarHeight"
                        )

                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .padding(horizontal = 12.dp)
                                .pointerInput(mediaVolume) {
                                    detectTapGestures { offset ->
                                        if (size.width > 0) mediaVolume.setFraction(offset.x / size.width)
                                    }
                                }
                                .pointerInput(mediaVolume) {
                                    detectHorizontalDragGestures(
                                        onDragStart = { isVolDragging = true },
                                        onDragEnd = { isVolDragging = false },
                                        onDragCancel = { isVolDragging = false },
                                        onHorizontalDrag = { change, _ ->
                                            change.consume()
                                            if (size.width > 0) mediaVolume.setFraction(change.position.x / size.width)
                                        }
                                    )
                                },
                            contentAlignment = Alignment.CenterStart
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(volBarHeight)
                                    .clip(CircleShape)
                                    .background(Color.White.copy(alpha = 0.24f))
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(volFraction)
                                        .fillMaxHeight()
                                        .clip(CircleShape)
                                        .background(if (yinConnected && !isVolDragging) palette.accentColor.copy(alpha = .62f) else Color.White.copy(alpha = if (isVolDragging) 0.98f else 0.82f))
                                ) {
                                    if (yinConnected && !isVolDragging) PlayerBarShimmer(palette.accentColor, Modifier.fillMaxSize())
                                }
                            }
                        }

                        Icon(
                            imageVector = Icons.Rounded.VolumeUp,
                            contentDescription = "Subir volumen",
                            tint = Color.White.copy(alpha = 0.58f),
                            modifier = Modifier.size(20.dp)
                        )
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    // 6. Bottom Bar (Lyrics, Shuffle, Up Next, Repeat, Queue)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            showLyrics = true
                        }, modifier = Modifier.size(44.dp)) {
                            Icon(
                                imageVector = Icons.Outlined.ChatBubbleOutline,
                                contentDescription = "Letras",
                                tint = Color.White.copy(alpha = 0.65f),
                                modifier = Modifier.size(21.dp)
                            )
                        }

                        IconButton(onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onShuffle()
                        }, modifier = Modifier.size(40.dp)) {
                            Icon(
                                imageVector = Icons.Rounded.Shuffle,
                                contentDescription = "Aleatorio",
                                tint = if (isShuffle) palette.accentColor else Color.White.copy(alpha = 0.48f),
                                modifier = Modifier.size(19.dp)
                            )
                        }

                        Column(
                            modifier = Modifier.weight(1f).padding(horizontal = 6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = "A CONTINUACIÓN",
                                color = Color.White.copy(alpha = 0.48f),
                                fontSize = 9.sp,
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = 1.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(Modifier.height(3.dp))
                            Text(
                                text = nextSong?.let { "${it.title} · ${it.artist}" }
                                    ?: "Sin canciones en cola",
                                color = Color.White.copy(alpha = 0.85f),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        IconButton(onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onRepeat()
                        }, modifier = Modifier.size(40.dp)) {
                            Icon(
                                imageVector = if (repeatMode == Player.REPEAT_MODE_ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                                contentDescription = "Repetir",
                                tint = if (repeatMode != Player.REPEAT_MODE_OFF) palette.accentColor else Color.White.copy(alpha = 0.48f),
                                modifier = Modifier.size(19.dp)
                            )
                        }

                        IconButton(
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                showQueue = true
                            },
                            modifier = Modifier.size(44.dp)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.FormatListBulleted,
                                contentDescription = "Cola",
                                tint = Color.White.copy(alpha = 0.65f),
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                    }
                )
            }
        }
    }

    if (showAudioSheet) {
        QuickAudioSheet(
            song = song,
            yin = yin,
            accent = themeAccent,
            onSetYinBypass = yinConnector::setDspBypass,
            onApplyYinPreset = yinConnector::applyPreset,
            onOpenYinApp = { yinConnector.openYinControl(context) },
            onOpenHiFi = onOpenHiFi,
            onDismiss = { showAudioSheet = false }
        )
    }

    if (showOptionsMenu) {
        SongOptionsMenuModal(
            song = song,
            onDownload = if (song.isOnline) ({ onYouTubeDownload(song) }) else null,
            isFavorite = isFavorite,
            onDismiss = { showOptionsMenu = false },
            onPlayNext = onPlayNext,
            onAddToQueue = onAddToQueue,
            onToggleFavorite = { onToggleFavorite(it) },
            onStartRadio = onStartRadio,
            cloudPlaylists = cloudPlaylists,
            onCreateCloudPlaylist = onCreateCloudPlaylist,
            onAddToCloudPlaylist = onAddToCloudPlaylist,
            artworkPalette = palette,
            playbackControls = { com.yang.player.ui.components.PlaybackModesRow(isShuffle, repeatMode, onShuffle, onRepeat) },
            watchLater = videoActions.preferences.watchLater.any { it.id == song.id },
            onWatchLater = videoActions.onSave
        )
    }
}

/** Measures the real controls first, including the device font scale. The footer
 * ends at the safe bottom edge. Artwork and handle follow the reference's upper
 * anchors independently, without moving or stretching the controls.
 */
@Composable
private fun PlayerLayout(
    viewportHeight: Dp,
    modifier: Modifier = Modifier,
    handle: @Composable () -> Unit,
    artwork: @Composable () -> Unit,
    controls: @Composable () -> Unit
) {
    Layout(
        modifier = modifier,
        content = {
            Box(contentAlignment = Alignment.Center) { handle() }
            Box { artwork() }
            Column { controls() }
        }
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val loose = Constraints(maxWidth = width)
        val handlePlaceable = measurables[0].measure(loose)
        val controlsPlaceable = measurables[2].measure(Constraints.fixedWidth(width))
        val gap = 24.dp.roundToPx()
        val viewport = viewportHeight.roundToPx()
        val artworkSize = minOf(
            width,
            360.dp.roundToPx(),
            (viewport - handlePlaceable.height - controlsPlaceable.height - gap * 2)
                .coerceAtLeast(120.dp.roundToPx())
        )
        val artworkPlaceable = measurables[1].measure(Constraints.fixed(artworkSize, artworkSize))
        val contentHeight = handlePlaceable.height + artworkSize + controlsPlaceable.height + gap * 2
        val height = constraints.constrainHeight(maxOf(viewport, contentHeight))
        val latestArtworkTop = height - controlsPlaceable.height - gap - artworkSize
        val artworkTop = (viewport * 0.105f).toInt()
            .coerceIn(handlePlaceable.height + gap, latestArtworkTop)
        val handleTop = (viewport * 0.015f).toInt()
            .coerceIn(0, artworkTop - handlePlaceable.height - gap)
        layout(width, height) {
            handlePlaceable.placeRelative((width - handlePlaceable.width) / 2, handleTop)
            artworkPlaceable.placeRelative((width - artworkSize) / 2, artworkTop)
            controlsPlaceable.placeRelative(0, height - controlsPlaceable.height)
        }
    }
}

@Composable
private fun CircleGlassButton(
    onClick: () -> Unit,
    content: @Composable () -> Unit
) {
    IconButton(
        onClick = onClick,
        modifier = Modifier.size(48.dp)
    ) {
        Box(
            modifier = Modifier.size(32.dp).clip(CircleShape)
                .background(Color.White.copy(alpha = 0.10f)),
            contentAlignment = Alignment.Center
        ) {
            content()
        }
    }
}

@Composable
private fun TrackMetadataPager(
    effectiveQueue: List<Song>,
    isLoopable: Boolean,
    totalPages: Int,
    pagerState: PagerState,
    modifier: Modifier = Modifier
) {
    val titlePage by remember(pagerState) { derivedStateOf { pagerState.currentPage } }
    Box(
        modifier = modifier
            .heightIn(min = 56.dp)
            .clipToBounds(),
        contentAlignment = Alignment.CenterStart
    ) {
        val pages = if (isLoopable) {
            (titlePage - 1..titlePage + 1).filter { it in 0 until totalPages }
        } else {
            listOf(0)
        }
        pages.forEach { page ->
            key(page) {
                val targetSong = effectiveQueue[page % effectiveQueue.size]
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .graphicsLayer {
                            val offset = if (isLoopable) (page - pagerState.currentPage) - pagerState.currentPageOffsetFraction else 0f
                            translationX = offset * size.width
                            alpha = (1f - abs(offset)).coerceIn(0f, 1f)
                        }
                ) {
                    val isCurrentSettled = !pagerState.isScrollInProgress && page == pagerState.settledPage
                    Text(
                        text = targetSong.title,
                        color = Color.White,
                        fontSize = 21.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.2).sp,
                        maxLines = 1,
                        modifier = if (isCurrentSettled) Modifier.basicMarquee(iterations = 3) else Modifier
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = targetSong.artist,
                        color = Color.White.copy(alpha = 0.68f),
                        fontSize = 18.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun PlayerProgressBar(
    progress: Float,
    currentPositionMs: Long,
    playbackProgress: StateFlow<Float>?,
    playbackPositionMs: StateFlow<Long>?,
    durationMs: Long,
    audioBadgeLabel: String,
    yinConnected: Boolean,
    onAudioBadgeClick: () -> Unit,
    accentColor: Color,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val liveProgress = playbackProgress?.collectAsState()?.value ?: progress
    val livePositionMs = playbackPositionMs?.collectAsState()?.value ?: currentPositionMs

    var isSeeking by remember { mutableStateOf(false) }
    var seekFraction by remember { mutableFloatStateOf(0f) }
    val currentFraction = (if (isSeeking) seekFraction else liveProgress).coerceIn(0f, 1f)
    val barHeight by animateDpAsState(
        targetValue = if (isSeeking) 11.dp else 6.dp,
        animationSpec = tween(160),
        label = "seekBarHeight"
    )

    Column(modifier = modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(22.dp)
                .pointerInput(durationMs) {
                    detectTapGestures { offset ->
                        val frac = (offset.x / size.width).coerceIn(0f, 1f)
                        onSeek((frac * durationMs).toLong())
                    }
                }
                .pointerInput(durationMs) {
                    detectHorizontalDragGestures(
                        onDragStart = { offset ->
                            isSeeking = true
                            seekFraction = (offset.x / size.width).coerceIn(0f, 1f)
                        },
                        onDragEnd = {
                            onSeek((seekFraction * durationMs).toLong())
                            isSeeking = false
                        },
                        onDragCancel = { isSeeking = false },
                        onHorizontalDrag = { change, _ ->
                            change.consume()
                            seekFraction = (change.position.x / size.width).coerceIn(0f, 1f)
                        }
                    )
                },
            contentAlignment = Alignment.CenterStart
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(barHeight)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.24f))
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(currentFraction)
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .background(
                            if (yinConnected && !isSeeking) accentColor.copy(alpha = .62f)
                            else Color.White.copy(alpha = if (isSeeking) 0.98f else 0.82f)
                        )
                ) {
                    if (yinConnected && !isSeeking) PlayerBarShimmer(accentColor, Modifier.fillMaxSize())
                }
            }
        }

        Spacer(modifier = Modifier.height(4.dp))

        // Timestamps row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            val curSec = if (isSeeking) {
                (seekFraction * durationMs / 1000).toLong()
            } else {
                livePositionMs / 1000
            }
            val remSec = (durationMs / 1000 - curSec).coerceAtLeast(0)

            Text(
                text = String.format("%d:%02d", curSec / 60, curSec % 60),
                color = Color.White.copy(alpha = 0.55f),
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium
            )
            Box(
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                val pillShape = RoundedCornerShape(999.dp)
                Row(
                    modifier = Modifier
                        .clip(pillShape)
                        .background(if (yinConnected) accentColor.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.08f))
                        .border(
                            0.75.dp,
                            if (yinConnected) accentColor.copy(alpha = 0.42f) else Color.White.copy(alpha = 0.14f),
                            pillShape
                        )
                        .clickable { onAudioBadgeClick() }
                        .padding(horizontal = 10.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (yinConnected) {
                        Icon(
                            imageVector = Icons.Rounded.GraphicEq,
                            contentDescription = null,
                            tint = accentColor,
                            modifier = Modifier.size(12.dp)
                        )
                    }
                    Text(
                        text = audioBadgeLabel,
                        color = if (yinConnected) Color.White else Color.White.copy(alpha = 0.78f),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Text(
                text = String.format("-%d:%02d", remSec / 60, remSec % 60),
                color = Color.White.copy(alpha = 0.55f),
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

@Composable
private fun PlayerNavButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    accentColor: Color,
    onSkip: () -> Unit,
    onSeekStep: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    var isSeeking by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    Box(
        modifier = modifier
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    var isLongPress = false

                    val waitJob = scope.launch {
                        delay(350)
                        isLongPress = true
                        isSeeking = true
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        var stepCount = 0
                        while (isActive) {
                            stepCount++
                            val step = if (stepCount > 8) 6000L else if (stepCount > 4) 4500L else 3000L
                            onSeekStep(step)
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            delay(140)
                        }
                    }

                    val upOrCancel = waitForUpOrCancellation()
                    waitJob.cancel()
                    isSeeking = false

                    if (upOrCancel != null && !isLongPress) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onSkip()
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (isSeeking) accentColor else Color.White,
            modifier = Modifier.size(50.dp)
        )
    }
}


