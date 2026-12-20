package com.yang.player

import android.Manifest
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.util.Rational
import androidx.activity.compose.BackHandler
import com.yang.player.ui.screens.CollectionDetailScreen
import com.yang.player.data.HomeRecommendations
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.Color
import com.yang.player.data.AppearancePreferences
import com.yang.player.data.ThemeMode
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.media3.common.util.UnstableApi
import com.yang.player.ui.components.BottomNavBar
import com.yang.player.ui.components.ArtworkAtmosphere
import com.yang.player.ui.components.PlayerDock
import com.yang.player.ui.components.YouTubeDownloadSheet
import com.yang.player.ui.components.YouTubeChannelSheet
import com.yang.player.ui.components.YouTubeVideoActions
import com.yang.player.ui.components.AppUpdatePrompt
import com.yang.player.ui.components.rememberYouTubeVideo
import com.yang.player.ui.components.FloatingMiniPlayer
import com.yang.player.ui.components.NavigationTab
import com.yang.player.ui.components.LibrarySourceSelector
import com.yang.player.model.LibrarySource
import com.yang.player.ui.screens.FullPlayerModal
import com.yang.player.ui.screens.DownloadsScreen
import com.yang.player.ui.screens.HiFiAudioScreen
import com.yang.player.ui.screens.HomeScreen
import com.yang.player.ui.screens.YouTubeHomeScreen
import com.yang.player.ui.screens.YouTubeSearchScreen
import com.yang.player.ui.components.enterMotion
import com.yang.player.ui.screens.YouScreen
import com.yang.player.ui.screens.SongsLibraryScreen
import com.yang.player.ui.theme.BackgroundDark
import com.yang.player.ui.theme.YangPlayerTheme
import com.yang.player.ui.theme.rememberArtworkPalette
import com.yang.player.ui.theme.LocalArtworkAccent
import com.yang.player.ui.theme.LocalOverlaySurface
import com.yang.player.ui.theme.overlaySurface
import com.yang.player.ui.viewmodel.PlayerViewModel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.delay
import kotlin.math.abs

@UnstableApi
class MainActivity : ComponentActivity() {

    private val viewModel: PlayerViewModel by viewModels()
    private var inVideoPictureInPicture by mutableStateOf(false)
    private val supportsVideoPictureInPicture by lazy { packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE) }
    private enum class VideoPipAction(val intentAction: String) {
        AUDIO_ONLY("com.yang.player.action.PIP_AUDIO_ONLY"),
        PREVIOUS("com.yang.player.action.PIP_PREVIOUS"),
        PLAY_PAUSE("com.yang.player.action.PIP_PLAY_PAUSE"),
        NEXT("com.yang.player.action.PIP_NEXT")
    }

    private val videoPipReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!isInPictureInPictureMode) return
            when (intent.action) {
                VideoPipAction.AUDIO_ONLY.intentAction -> finish()
                VideoPipAction.PREVIOUS.intentAction -> viewModel.previous()
                VideoPipAction.PLAY_PAUSE.intentAction -> viewModel.togglePlayPause()
                VideoPipAction.NEXT.intentAction -> viewModel.next()
            }
        }
    }
    private fun videoPipAction(action: VideoPipAction, icon: Int, title: String, description: String = title): RemoteAction {
        val intent = PendingIntent.getBroadcast(
            this, 0, Intent(action.intentAction).setPackage(packageName), PendingIntent.FLAG_IMMUTABLE
        )
        return RemoteAction(Icon.createWithResource(this, icon), title, description, intent)
    }

    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val audioGranted = hasAudioPermission()
        if (audioGranted) {
            viewModel.scanLocalDeviceAudio()
        }
        com.yang.player.audio.AudioEngineStore.get(this).refreshRoute()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        volumeControlStream = android.media.AudioManager.STREAM_MUSIC
        if (supportsVideoPictureInPicture) ContextCompat.registerReceiver(
            this, videoPipReceiver, IntentFilter().apply { VideoPipAction.entries.forEach { addAction(it.intentAction) } },
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        enableEdgeToEdge()
        checkPermissions()
        com.yang.player.online.OnlinePlayback.warmUp()
        com.yang.player.online.SmartYouTubeCache.scheduleSync(applicationContext)

        setContent {
            YangPlayerTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = BackgroundDark
                ) {
                    YangPlayerRootApp(
                        viewModel = viewModel,
                        onRescan = { if (hasAudioPermission()) viewModel.scanLocalDeviceAudio() else checkPermissions() },
                        pictureInPicture = inVideoPictureInPicture,
                        onEnterPictureInPicture = if (supportsVideoPictureInPicture) ::openVideoPictureInPicture else null,
                        onAutoPictureInPicture = ::setVideoAutoPictureInPicture
                    )
                }
            }
        }
    }

    private fun hasAudioPermission(): Boolean = ContextCompat.checkSelfPermission(this,
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE
    ) == PackageManager.PERMISSION_GRANTED

    private fun checkPermissions() {
        val permissionsToRequest = mutableListOf<String>()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_AUDIO)
                != PackageManager.PERMISSION_GRANTED
            ) {
                permissionsToRequest.add(Manifest.permission.READ_MEDIA_AUDIO)
            }
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                permissionsToRequest.add(Manifest.permission.POST_NOTIFICATIONS)
            }
        } else {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED
            ) {
                permissionsToRequest.add(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT)
                != PackageManager.PERMISSION_GRANTED
            ) {
                permissionsToRequest.add(Manifest.permission.BLUETOOTH_CONNECT)
            }
        }

        if (permissionsToRequest.isNotEmpty()) {
            requestPermissionLauncher.launch(permissionsToRequest.toTypedArray())
        } else {
            viewModel.scanLocalDeviceAudio()
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshPlaybackState()
        viewModel.refreshHomeRecommendations()
    }

    override fun onDestroy() {
        if (supportsVideoPictureInPicture) unregisterReceiver(videoPipReceiver)
        super.onDestroy()
    }

    private fun pictureInPictureParams(automatic: Boolean): PictureInPictureParams {
        val playing = viewModel.playerState.value.isPlaying
        val audioOnly = videoPipAction(
            VideoPipAction.AUDIO_ONLY, R.drawable.ic_pip_audio_only, "Solo audio",
            "Cerrar la ventana de video y seguir escuchando"
        )
        val actions = buildList {
            if (maxNumPictureInPictureActions >= 4) add(audioOnly)
            add(videoPipAction(VideoPipAction.PREVIOUS, android.R.drawable.ic_media_previous, "Anterior"))
            add(if (playing) videoPipAction(VideoPipAction.PLAY_PAUSE, android.R.drawable.ic_media_pause, "Pausar")
                else videoPipAction(VideoPipAction.PLAY_PAUSE, android.R.drawable.ic_media_play, "Reproducir"))
            add(videoPipAction(VideoPipAction.NEXT, android.R.drawable.ic_media_next, "Siguiente"))
        }
        return PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).apply {
            setActions(actions)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) setCloseAction(audioOnly)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) setAutoEnterEnabled(automatic)
        }.build()
    }

    private fun openVideoPictureInPicture() {
        if (!supportsVideoPictureInPicture || isInPictureInPictureMode) return
        if (!viewModel.isFullPlayerVisible.value || !viewModel.youtubeVideoEnabled.value ||
            viewModel.playerState.value.currentSong?.isOnline != true) return
        runCatching { enterPictureInPictureMode(pictureInPictureParams(false)) }
    }

    private fun setVideoAutoPictureInPicture(enabled: Boolean) {
        if (supportsVideoPictureInPicture) {
            runCatching { setPictureInPictureParams(pictureInPictureParams(enabled)) }
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && viewModel.playerState.value.isPlaying) openVideoPictureInPicture()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inVideoPictureInPicture = isInPictureInPictureMode
    }
}

@UnstableApi
@Composable
fun YangPlayerRootApp(
    viewModel: PlayerViewModel,
    onRescan: () -> Unit = { viewModel.scanLocalDeviceAudio() },
    pictureInPicture: Boolean = false,
    onEnterPictureInPicture: (() -> Unit)? = null,
    onAutoPictureInPicture: (Boolean) -> Unit = {}
) {
    com.yang.player.ui.components.SongDeletionHost(onDeleted = viewModel::removeDeletedSong) {
        YangPlayerContent(viewModel, onRescan, pictureInPicture, onEnterPictureInPicture, onAutoPictureInPicture)
    }
}

@UnstableApi
@Composable
private fun YangPlayerContent(
    viewModel: PlayerViewModel,
    onRescan: () -> Unit,
    pictureInPicture: Boolean,
    onEnterPictureInPicture: (() -> Unit)?,
    onAutoPictureInPicture: (Boolean) -> Unit
) {
    var updateRequest by remember { mutableIntStateOf(0) }
    val screenStateHolder = rememberSaveableStateHolder()
    val librarySource by viewModel.librarySource.collectAsState()
    val isYouTube = librarySource == LibrarySource.YOUTUBE
    val sourceSelector: @Composable () -> Unit = {
        LibrarySourceSelector(librarySource, viewModel::selectLibrarySource)
    }
    val cloudMode by viewModel.cloudMode.collectAsState()
    val cloudLoading by viewModel.cloudLoading.collectAsState()
    val cloudStatus by viewModel.cloudStatus.collectAsState()
    val downloadedCloudIds by viewModel.downloadedCloudIds.collectAsState()
    val cloudStreamQuality by viewModel.cloudStreamQuality.collectAsState()
    val cloudPlaylists by viewModel.cloudPlaylists.collectAsState()
    val playerState by viewModel.playerState.collectAsState()
    val selectedCategory by viewModel.selectedCategory.collectAsState()
    val selectedTab by viewModel.selectedTab.collectAsState()
    val featuredSongs by viewModel.featuredSongs.collectAsState()
    val suggestedSongs by viewModel.suggestedSongs.collectAsState()
    val recommendedAlbums by viewModel.recommendedAlbums.collectAsState()
    val favoriteSongs by viewModel.favoriteSongs.collectAsState()
    val allFavoriteIds by viewModel.allFavoriteIds.collectAsState()
    val allSongs by viewModel.allSongs.collectAsState()
    val albums by viewModel.albums.collectAsState()
    val collections by viewModel.collections.collectAsState()
    val account by viewModel.online.account.collectAsState()
    val isFullPlayerVisible by viewModel.isFullPlayerVisible.collectAsState()
    val youtubeDownloadSong by viewModel.youtubeDownloadSong.collectAsState()
    val youtubeVideoEnabled by viewModel.youtubeVideoEnabled.collectAsState()
    val youtubePreferences by viewModel.online.preferences.collectAsState()
    val youtubeChannel by viewModel.online.channel.collectAsState()
    val currentVideoSong = playerState.currentSong?.takeIf { youtubeVideoEnabled && it.isOnline }
    val allowAutoPip = isFullPlayerVisible && currentVideoSong != null && playerState.isPlaying
    LaunchedEffect(allowAutoPip, playerState.isPlaying) { onAutoPictureInPicture(allowAutoPip) }
    val preparedVideo = if (currentVideoSong != null) {
        rememberYouTubeVideo(
            currentVideoSong, playerState.currentIndex, isFullPlayerVisible, viewModel::videoClock
        )
    } else null
    val video = preparedVideo.takeIf { isFullPlayerVisible }
    val libraryDestination by viewModel.libraryDestination.collectAsState()
    val globalDetail = libraryDestination?.key?.isNotBlank() == true
    val detailTracks = remember(libraryDestination, collections) { when(libraryDestination?.page) {
        "albums" -> collections.songsByAlbum(libraryDestination?.key.orEmpty())
        "artists" -> collections.songsByArtist(libraryDestination?.key.orEmpty())
        else -> emptyList()
    } }
    val globalCover = if(globalDetail) detailTracks.firstOrNull { it.artworkUri != null } ?: detailTracks.firstOrNull() else null
    val isArtistDetail = globalDetail && libraryDestination?.page == "artists"
    val artistPhoto = com.yang.player.data.rememberArtistPhoto(if (isArtistDetail) libraryDestination?.title else null)
    val effectiveDetailArtwork = if (isArtistDetail && !artistPhoto.isNullOrBlank()) artistPhoto else globalCover?.artworkUri
    BackHandler(globalDetail && !isFullPlayerVisible) { viewModel.consumeLibraryDestination() }
    // Keep the artwork palette warm while browsing, so opening the sheet never
    // starts with a different fallback color or repeats artwork extraction.
    val playingPalette = rememberArtworkPalette(playerState.currentSong)
    val libraryPalette = rememberArtworkPalette(effectiveDetailArtwork, globalCover)
    val artworkPalette = if ((effectiveDetailArtwork != null || globalCover != null) && !isFullPlayerVisible) libraryPalette else playingPalette
    val artworkAccent = artworkPalette.accentColor // The backdrop animates in drawing; avoid recomposing the whole UI every frame.
    val backdropLayer = rememberGraphicsLayer()
    var backdropOrigin by remember { mutableStateOf(Offset.Zero) }
    var compactDock by remember { mutableStateOf(false) }
    val density = LocalDensity.current
    var dockHeight by remember { mutableStateOf(172.dp) }
    var playerExpandFraction by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    var requestSearchFocus by remember { mutableStateOf(false) }
    var revealSongId by remember { mutableStateOf<String?>(null) }
    val scrollEvents = remember {
        MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    }
    val dockScrollConnection = remember {
        object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (abs(consumed.y) > 0.5f) scrollEvents.tryEmit(Unit)
                return Offset.Zero
            }
        }
    }
    LaunchedEffect(scrollEvents) {
        scrollEvents.collectLatest {
            compactDock = true
            // Includes fling events: expansion waits until scrolling has settled.
            delay(1800)
            compactDock = false
        }
    }
    LaunchedEffect(selectedTab, isFullPlayerVisible) { compactDock = false }

    val context = LocalContext.current
    val appearancePrefs = remember { AppearancePreferences.get(context) }
    val appearanceConfig by appearancePrefs.config.collectAsState()

    val effectiveAccent = when (appearanceConfig.themeMode) {
        ThemeMode.DYNAMIC -> artworkAccent
        ThemeMode.OLED_BLACK -> Color(0xFFE2E8F0)
        ThemeMode.CUSTOM_ACCENT -> runCatching { Color(android.graphics.Color.parseColor(appearanceConfig.staticAccentHex)) }.getOrDefault(Color(0xFF007AFF))
    }

    val effectiveBackground = when (appearanceConfig.themeMode) {
        ThemeMode.OLED_BLACK -> Color.Black
        else -> BackgroundDark
    }

    val showAtmosphere = appearanceConfig.themeMode == ThemeMode.DYNAMIC
    val useDockBlur = !showAtmosphere && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    CompositionLocalProvider(
        LocalArtworkAccent provides effectiveAccent,
        LocalOverlaySurface provides overlaySurface(appearanceConfig.themeMode, artworkPalette, effectiveAccent)
    ) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(effectiveBackground)
    ) {
        // Main Screen Area based on selected bottom tab (scales smoothly back when FullPlayer opens)
        Box(modifier = Modifier.fillMaxSize()
            .graphicsLayer {
                if (playerExpandFraction > 0.001f) {
                    val s = androidx.compose.ui.util.lerp(1f, 0.94f, playerExpandFraction)
                    scaleX = s
                    scaleY = s
                    shape = RoundedCornerShape((22f * playerExpandFraction).dp)
                    clip = true
                }
            }
            .background(effectiveBackground)
            .onGloballyPositioned { backdropOrigin = it.positionInRoot() }
            .drawWithContent {
                if (useDockBlur) {
                    backdropLayer.record { this@drawWithContent.drawContent() }
                    drawLayer(backdropLayer)
                } else {
                    drawContent()
                }
            }
        ) {
            if (showAtmosphere) {
                ArtworkAtmosphere(artworkPalette)
            }
            // Insets protect content, while the atmosphere still fills system bars.
            Box(Modifier.fillMaxSize().then(if(globalDetail) Modifier else Modifier.statusBarsPadding())
                .enterMotion(Triple(selectedTab, librarySource, globalDetail))
                .nestedScroll(dockScrollConnection)) {
            if(globalDetail) {
                CollectionDetailScreen(libraryDestination?.title.orEmpty(), libraryDestination?.page == "artists", detailTracks, favoriteSongs.map { it.id }.toSet(), playerState.currentSong?.id, playerState.isPlaying,
                    dockHeight + 12.dp, onBack=viewModel::consumeLibraryDestination, onPlay=viewModel::playSong,
                    onPlayNext=viewModel::playNext, onAddToQueue=viewModel::addToQueue, onFavorite=viewModel::toggleFavorite, onAddCollection=viewModel::addSongsToQueue,
                    onStartRadio = if (cloudMode) viewModel::startCloudRadio else null,
                    cloudPlaylists = cloudPlaylists,
                    onCreateCloudPlaylist = viewModel::createCloudPlaylist,
                    onAddToCloudPlaylist = viewModel::addToCloudPlaylist,
                    onSearchMissingTrack = { title, artist, album, durationMs -> viewModel.online.findTrack(title, artist, album, durationMs) },
                    onPlayOnline = { song -> viewModel.playOnlineSong(song, listOf(song)) },
                    onDownloadOnline = viewModel::openYouTubeDownload)
            } else { screenStateHolder.SaveableStateProvider(
                if (selectedTab == NavigationTab.INICIO || selectedTab == NavigationTab.CANCIONES) "$selectedTab-$librarySource" else selectedTab.name
            ) {
            Column(Modifier.fillMaxSize()) {
                if (librarySource == LibrarySource.NAVIDROME && (selectedTab == NavigationTab.INICIO || selectedTab == NavigationTab.CANCIONES)) {
                    when {
                        cloudLoading && selectedTab == NavigationTab.INICIO ->
                            androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
                        cloudStatus != null -> androidx.compose.material3.TextButton(onClick = viewModel::reloadCloudLibrary) {
                            androidx.compose.material3.Text(cloudStatus.orEmpty() + " · Reintentar")
                        }
                    }
                }
            when (selectedTab) {
                NavigationTab.INICIO -> {
                    if (isYouTube) {
                        val youtubeHistory by viewModel.youtubeHistory.collectAsState()
                        YouTubeHomeScreen(
                            online = viewModel.online, history = youtubeHistory, bottomPadding = dockHeight + 12.dp,
                            sourceSelector = sourceSelector,
                            onSearch = { link ->
                                viewModel.consumeLibraryDestination()
                                if (link != null) {
                                    requestSearchFocus = false
                                    viewModel.online.search(link)
                                } else {
                                    if (viewModel.online.state.value.activePlaylist != null) viewModel.online.clearSearch()
                                    requestSearchFocus = true
                                }
                                viewModel.selectTab(NavigationTab.CANCIONES)
                            },
                            onAccount = viewModel::openYouTubeAccount,
                            onPlay = viewModel::playYouTubeSearchSong,
                            onResume = viewModel::resumeYouTube,
                            onPlaylist = { playlist ->
                                viewModel.online.openPlaylist(playlist)
                                viewModel.selectTab(NavigationTab.CANCIONES)
                            },
                            onFeedback = viewModel::dismissYouTubeRecommendation,
                            currentSongId = playerState.currentSong?.id,
                            isPlaying = playerState.isPlaying,
                            onPlayToggle = { song ->
                                if (playerState.currentSong?.id == song.id) viewModel.togglePlayPause()
                                else viewModel.playYouTubeSearchSong(song)
                            }
                        )
                    } else {
                    val playlists by viewModel.homePlaylists.collectAsState()
                    HomeScreen(
                        onPlaylists = viewModel::openPlaylists,
                        suggestedSongs = suggestedSongs,
                        recommendedAlbums = recommendedAlbums,
                        onFeaturedSongSelected = { song, queue -> viewModel.playFeaturedSong(song, queue) },
                        bottomContentPadding = dockHeight + 12.dp,
                        userName = account.name,
                        profileImageUrl = account.avatar,
                        selectedCategory = selectedCategory,
                        onCategorySelected = { viewModel.selectCategory(it) },
                        featuredSongs = featuredSongs,
                        favoriteSongs = favoriteSongs,
                        albums = albums,
                        artists = collections.artists,
                        allPlaylists = playlists,
                        currentPlayingSongId = playerState.currentSong?.id,
                        isPlaying = playerState.isPlaying,
                        onSongSelected = viewModel::playSong,
                        onAlbumSelected = viewModel::openAlbum,
                        onArtistSelected = viewModel::openArtist,
                        onPlayToggle = { song -> viewModel.toggleFeaturedSong(song) },
                        onProfileClick = { viewModel.selectTab(NavigationTab.TU) },
                        onViewAllFavorites = viewModel::openFavorites,
                        isCloudMode = cloudMode,
                        onPlayNext = { song -> viewModel.playNext(song) },
                        onAddToQueue = { song -> viewModel.addToQueue(song) },
                        onToggleFavorite = { song -> viewModel.toggleFavorite(song) },
                        onViewAlbum = viewModel::openAlbumByName,
                        onViewArtist = viewModel::openArtist,
                        onStartRadio = if (cloudMode) viewModel::startCloudRadio else null,
                        cloudPlaylists = cloudPlaylists,
                        onCreateCloudPlaylist = viewModel::createCloudPlaylist,
                        onAddToCloudPlaylist = viewModel::addToCloudPlaylist,
                        sourceSelector = sourceSelector
                    )
                    }
                }
                NavigationTab.CANCIONES -> {
                    val shownFavorites by (if (isYouTube) viewModel.youtubeFavoriteSongs else viewModel.favoriteSongs).collectAsState()
                    if (isYouTube) YouTubeSearchScreen(
                        online = viewModel.online, favorites = shownFavorites,
                        currentSongId = playerState.currentSong?.id, playing = playerState.isPlaying,
                        requestFocus = requestSearchFocus, onFocusHandled = { requestSearchFocus = false },
                        sourceSelector = sourceSelector, onPlay = viewModel::playYouTubeSearchSong,
                        onPlaylistSong = viewModel::playOnlineSong, onNext = viewModel::playNext,
                        onQueue = viewModel::addToQueue, onFavorite = viewModel::toggleFavorite,
                        onDownload = viewModel::openYouTubeDownload,
                        playbackError = playerState.playbackError.takeIf { playerState.currentSong?.isOnline == true },
                        onRetryPlayback = viewModel::retryPlayback,
                        bottomPadding = dockHeight + 12.dp
                    ) else SongsLibraryScreen(
                        onAudioSettings = { viewModel.selectTab(NavigationTab.HI_FI) },
                        requestSearchFocus = requestSearchFocus,
                        onSearchFocusHandled = { requestSearchFocus = false },
                        revealSongId = revealSongId,
                        onRevealSongHandled = { revealSongId = null },
                        isPlaying = playerState.isPlaying,
                        songs = allSongs,
                        favoriteSongs = shownFavorites,
                        currentPlayingSongId = playerState.currentSong?.id,
                        onSongSelected = viewModel::playSong,
                        onPlayNext = { song -> viewModel.playNext(song) },
                        onAddToQueue = { song -> viewModel.addToQueue(song) },
                        onToggleFavorite = { song -> viewModel.toggleFavorite(song) },
                        onViewAlbum = viewModel::openAlbumByName,
                        onViewArtist = viewModel::openArtist,
                        cloudDownloadName = viewModel::cloudDownloadName,
                        onCloudDownload = viewModel::downloadCloudSong,
                        isCloudMode = librarySource == LibrarySource.NAVIDROME,
                        isCloudRefreshing = librarySource == LibrarySource.NAVIDROME && cloudLoading,
                        onCloudRefresh = viewModel::reloadCloudLibrary,
                        downloadedCloudIds = downloadedCloudIds,
                        streamQuality = cloudStreamQuality,
                        onStreamQualitySelected = viewModel::setCloudStreamQuality,
                        cloudPlaylists = cloudPlaylists,
                        onCreateCloudPlaylist = viewModel::createCloudPlaylist,
                        onAddToCloudPlaylist = viewModel::addToCloudPlaylist,
                        onStartRadio = if (cloudMode) viewModel::startCloudRadio else null,
                        sourceSelector = sourceSelector
                    )
                }
                NavigationTab.HI_FI -> {
                    HiFiAudioScreen(playerState = playerState, bottomContentPadding = dockHeight + 12.dp)
                }
                NavigationTab.DESCARGADAS -> {
                    if (isYouTube) DownloadsScreen(
                        bottomPadding = dockHeight + 12.dp,
                        currentSong = playerState.currentSong,
                        isPlaying = playerState.isPlaying,
                        onPlayAudio = viewModel::openAudio,
                        onDeletedAudio = viewModel::removeDeletedSong,
                        sourceSelector = sourceSelector
                    )
                }
                NavigationTab.TU -> {
                    YouScreen(viewModel, dockHeight + 12.dp,
                        onSongs = { viewModel.selectTab(NavigationTab.CANCIONES) },
                        onRescan = onRescan,
                        onCheckUpdates = { updateRequest++ })
                }
            }
            } } }
            }
        }

        PlayerDock(
            compact = compactDock,
            selectedTab = selectedTab,
            currentSong = playerState.currentSong,
            isPlaying = playerState.isPlaying,
            themeMode = appearanceConfig.themeMode,
            ambientColor = artworkPalette.midColor,
            showDownloads = isYouTube,
            playbackProgress = viewModel.playbackProgress,
            onPrevious = { viewModel.previous() },
            backdropLayer = if (useDockBlur) backdropLayer else null,
            backdropOrigin = backdropOrigin,
            onTabSelected = { compactDock = false; viewModel.consumeLibraryDestination(); viewModel.selectTab(it) },
            onHome = { compactDock = false },
            onSearch = {
                requestSearchFocus = true
                revealSongId = null
                viewModel.consumeLibraryDestination()
                viewModel.selectTab(NavigationTab.CANCIONES)
            },
            onOpenPlayer = { viewModel.showFullPlayer() },
            onPlayPause = { viewModel.togglePlayPause() },
            onNext = { viewModel.next() },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .onSizeChanged { size -> dockHeight = with(density) { size.height.toDp() } }
                .navigationBarsPadding()
        )

        val nextSong = playerState.queue.getOrNull(playerState.nextIndex)
        val previousSong = playerState.queue.getOrNull(playerState.previousIndex)

        if (playerExpandFraction > 0.001f) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.35f * playerExpandFraction))
            )
        }

        // Unified In-Place Full Player Surface (springs seamlessly from MiniPlayer)
        // High frequency progress flows are collected ONLY inside the progress component
        if (isFullPlayerVisible || playerExpandFraction > 0.001f) {
            FullPlayerModal(
                palette = playingPalette,
                visible = isFullPlayerVisible,
                onExpandFractionChanged = { playerExpandFraction = it },
                song = playerState.currentSong,
                queue = playerState.queue,
                currentIndex = playerState.currentIndex,
                nextSong = nextSong,
                previousSong = previousSong,
                isPlaying = playerState.isPlaying,
                playbackProgress = viewModel.playbackProgress,
                playbackPositionMs = viewModel.playbackPositionMs,
                durationMs = playerState.durationMs,
                video = video,
                pictureInPicture = pictureInPicture,
                videoActions = YouTubeVideoActions(
                    preferences = youtubePreferences,
                    onSave = viewModel.online::toggleWatchLater,
                    onChannel = { track ->
                        viewModel.hideFullPlayer()
                        viewModel.online.openChannel(track)
                    },
                    onFeedback = viewModel::dismissYouTubeRecommendation,
                    onAutoplay = viewModel::setYouTubeAutoplay,
                    onSpeed = viewModel::setYouTubeVideoSpeed,
                    onAudioOnly = { viewModel.setYouTubeVideoEnabled(false) },
                    onPictureInPicture = onEnterPictureInPicture
                ),
                loadRelatedVideos = viewModel.online::relatedVideos,
                onPlaySuggestedVideo = viewModel::playSuggestedVideo,
                onYouTubeDownload = viewModel::openYouTubeDownload,
                isFavorite = playerState.currentSong?.id in allFavoriteIds,
                isShuffle = playerState.isShuffle,
                repeatMode = playerState.repeatMode,
                onShuffle = viewModel::toggleShuffle,
                onRepeat = viewModel::cycleRepeat,
                onDismiss = {
                    revealSongId = playerState.currentSong?.id
                    viewModel.hideFullPlayer()
                },
                onPlayPause = { viewModel.togglePlayPause() },
                onNext = { viewModel.next() },
                onPrevious = { viewModel.previous() },
                onSeek = { pos -> viewModel.seekTo(pos) },
                onQueueSelect = { index -> viewModel.selectQueueItem(index) },
                onQueueMove = { from, to -> viewModel.moveQueueItem(from, to) },
                onHarmonicSort = { viewModel.sortQueueHarmonically() },
                onToggleFavorite = { song -> viewModel.toggleFavorite(song) },
                onPlayNext = { song -> viewModel.playNext(song) },
                onAddToQueue = { song -> viewModel.addToQueue(song) },
                onStartRadio = if (cloudMode) viewModel::startCloudRadio else null,
                cloudPlaylists = cloudPlaylists,
                onCreateCloudPlaylist = viewModel::createCloudPlaylist,
                onAddToCloudPlaylist = viewModel::addToCloudPlaylist,
                onOpenHiFi = {
                    viewModel.hideFullPlayer()
                    viewModel.selectTab(NavigationTab.HI_FI)
                }
            )
        }
        youtubeChannel?.let { page ->
            YouTubeChannelSheet(
                page, viewModel.online,
                onPlay = { song ->
                    viewModel.online.closeChannel()
                    viewModel.playYouTubeSearchSong(song)
                },
                onPlaylist = { playlist ->
                    viewModel.online.closeChannel()
                    viewModel.consumeLibraryDestination()
                    viewModel.selectLibrarySource(LibrarySource.YOUTUBE)
                    viewModel.online.openPlaylist(playlist)
                    viewModel.selectTab(NavigationTab.CANCIONES)
                }
            )
        }
        youtubeDownloadSong?.let { download ->
            YouTubeDownloadSheet(
                song = download,
                palette = if (playerState.currentSong?.id == download.id) playingPalette else rememberArtworkPalette(download),
                themeMode = appearanceConfig.themeMode,
                onDismiss = viewModel::closeYouTubeDownload
            )
        }
        AppUpdatePrompt(updateRequest)
    }
    }
}
