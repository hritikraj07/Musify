package com.musify.app

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.ui.unit.IntOffset
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.Alignment
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import com.musify.designsystem.theme.LocalReduceMotion
import com.musify.designsystem.theme.MusifyCollapsibleBottomBar
import com.musify.designsystem.theme.MusifyMotion
import com.musify.designsystem.theme.MusifyNavTab
import com.musify.designsystem.theme.MusifyTheme
import com.musify.designsystem.theme.MusifyThemeTokens
import com.musify.domain.repository.SettingsRepository
import com.musify.feature.home.HomeScreen
import com.musify.feature.home.HomeViewModel
import com.musify.feature.library.LibraryScreen
import com.musify.feature.library.LibrarySection
import com.musify.feature.library.LibraryViewModel
import java.io.File
import android.content.Intent
import com.musify.feature.lyrics.LyricsScreen
import com.musify.feature.lyrics.LyricsViewModel
import com.musify.feature.player.MiniPlayerBar
import com.musify.feature.player.NowPlayingScreen
import com.musify.feature.player.PlayerViewModel
import com.musify.feature.player.QueueScreen
import com.musify.feature.search.SearchScreen
import com.musify.feature.search.SearchViewModel
import com.musify.feature.settings.AccountAuthScreen
import com.musify.feature.settings.ListenTogetherScreen
import com.musify.feature.settings.ListenTogetherViewModel
import com.musify.feature.settings.ProfileScreen
import com.musify.feature.settings.SettingsScreen
import com.musify.feature.settings.SettingsViewModel
import com.musify.feature.settings.SpotifyImportScreen
import com.musify.feature.settings.SpotifyImportViewModel
import com.musify.feature.settings.StatsAndWrappedScreen
import com.musify.feature.settings.StatsAndWrappedViewModel
import com.musify.platform.android.mediastore.MediaStoreLocalMusicProvider
import android.net.Uri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.runtime.DisposableEffect
import kotlinx.coroutines.flow.MutableStateFlow
import org.koin.android.ext.android.inject

private sealed interface MusifyDeepLink {
    data class SpotifyCallback(val code: String?, val state: String?, val error: String?) : MusifyDeepLink
    data class ListenTogetherInvite(val roomCode: String?) : MusifyDeepLink
}

private enum class RootTab(val label: String) {
    HOME("Home"),
    SEARCH("Search"),
    LIBRARY("Library")
}

class MainActivity : ComponentActivity() {

    private val settingsRepository: SettingsRepository by inject()
    private val homeViewModel: HomeViewModel by inject()
    private val searchViewModel: SearchViewModel by inject()
    private val libraryViewModel: LibraryViewModel by inject()
    private val playerViewModel: PlayerViewModel by inject()
    private val lyricsViewModel: LyricsViewModel by inject()
    private val settingsViewModel: SettingsViewModel by inject()
    private val spotifyImportViewModel: SpotifyImportViewModel by inject()
    private val listenTogetherViewModel: ListenTogetherViewModel by inject()
    private val statsAndWrappedViewModel: StatsAndWrappedViewModel by inject()
    private val pendingDeepLink = MutableStateFlow<MusifyDeepLink?>(null)

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* Media notification continues gracefully regardless */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        requestNotificationPermissionIfNeeded()
        handleIncomingDeepLink(intent)

        setContent {
            val appSettings by settingsRepository.settings.collectAsState()
            val context = LocalContext.current
            val audioPermissionLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission()
            ) { _ ->
                libraryViewModel.refreshLocalAudioIfPermitted()
            }
            var pendingArtworkPlaylistId by remember { mutableStateOf<String?>(null) }
            val playlistArtPickerLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.PickVisualMedia()
            ) { uri ->
                val playlistId = pendingArtworkPlaylistId
                pendingArtworkPlaylistId = null
                if (uri != null && playlistId != null) {
                    runCatching {
                        val safeId = playlistId.replace(Regex("[^A-Za-z0-9_-]"), "_").take(64)
                        val artDir = File(context.filesDir, "playlist_art").apply { mkdirs() }
                        val dest = File(artDir, "cover_${safeId}.jpg")
                        if (!dest.canonicalPath.startsWith(artDir.canonicalPath + File.separator)) {
                            return@runCatching
                        }
                        val temp = File(artDir, "cover_${safeId}.tmp")
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            temp.outputStream().use { output -> input.copyTo(output) }
                        }
                        if (temp.exists() && temp.length() > 0L) {
                            if (dest.exists()) dest.delete()
                            if (temp.renameTo(dest)) {
                                libraryViewModel.updatePlaylistArtwork(playlistId, "file://${dest.absolutePath}")
                            }
                        } else {
                            temp.delete()
                        }
                    }
                }
            }

            val reduceMotion = remember(context) {
                runCatching {
                    Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
                }.getOrDefault(false)
            }

            MusifyTheme(themeMode = appSettings.themeMode, reduceMotion = reduceMotion) {
                SystemBarAppearanceSync()
                MusifyAndroidRoot(
                    homeViewModel = homeViewModel,
                    searchViewModel = searchViewModel,
                    libraryViewModel = libraryViewModel,
                    playerViewModel = playerViewModel,
                    lyricsViewModel = lyricsViewModel,
                    settingsViewModel = settingsViewModel,
                    spotifyImportViewModel = spotifyImportViewModel,
                    listenTogetherViewModel = listenTogetherViewModel,
                    statsAndWrappedViewModel = statsAndWrappedViewModel,
                    pendingDeepLink = pendingDeepLink,
                    onConsumeDeepLink = { pendingDeepLink.value = null },
                    onRequestAudioPermission = {
                        audioPermissionLauncher.launch(MediaStoreLocalMusicProvider.requiredAudioPermission())
                    },
                    onEnsureNotificationPermission = {
                        requestNotificationPermissionIfNeeded()
                    },
                    onPickPlaylistArtwork = { playlistId ->
                        pendingArtworkPlaylistId = playlistId
                        playlistArtPickerLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingDeepLink(intent)
    }

    private fun handleIncomingDeepLink(intent: Intent?) {
        val data = intent?.data ?: return
        if (!data.scheme.equals("musify", ignoreCase = true)) return
        when (data.host?.lowercase()) {
            "spotify-callback" -> {
                pendingDeepLink.value = MusifyDeepLink.SpotifyCallback(
                    code = data.getQueryParameter("code"),
                    state = data.getQueryParameter("state"),
                    error = data.getQueryParameter("error")
                )
            }
            "listen-together" -> {
                pendingDeepLink.value = MusifyDeepLink.ListenTogetherInvite(
                    roomCode = data.getQueryParameter("code")
                )
            }
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
}

@Composable
private fun SystemBarAppearanceSync() {
    val isDark = MusifyThemeTokens.colors.isDark
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = !isDark
            controller.isAppearanceLightNavigationBars = !isDark
        }
    }
}

@Composable
private fun MusifyAndroidRoot(
    homeViewModel: HomeViewModel,
    searchViewModel: SearchViewModel,
    libraryViewModel: LibraryViewModel,
    playerViewModel: PlayerViewModel,
    lyricsViewModel: LyricsViewModel,
    settingsViewModel: SettingsViewModel,
    spotifyImportViewModel: SpotifyImportViewModel,
    listenTogetherViewModel: ListenTogetherViewModel,
    statsAndWrappedViewModel: StatsAndWrappedViewModel,
    pendingDeepLink: MutableStateFlow<MusifyDeepLink?>,
    onConsumeDeepLink: () -> Unit,
    onRequestAudioPermission: () -> Unit,
    onEnsureNotificationPermission: () -> Unit,
    onPickPlaylistArtwork: (String) -> Unit
) {
    val colors = MusifyThemeTokens.colors
    val playerUi by playerViewModel.uiState.collectAsState()
    val deepLink by pendingDeepLink.collectAsState()
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                listenTogetherViewModel.onAppResumed()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var currentTab by rememberSaveable { mutableStateOf(RootTab.HOME) }
    var homeScrollToTopTrigger by remember { mutableIntStateOf(0) }
    var searchFocusTrigger by remember { mutableIntStateOf(0) }
    var showNowPlaying by rememberSaveable { mutableStateOf(false) }
    var showQueue by rememberSaveable { mutableStateOf(false) }
    var showLyrics by rememberSaveable { mutableStateOf(false) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    var showProfile by rememberSaveable { mutableStateOf(false) }
    var showAccountSheet by rememberSaveable { mutableStateOf(false) }
    var showSpotifyImport by rememberSaveable { mutableStateOf(false) }
    var showListenTogether by rememberSaveable { mutableStateOf(false) }
    var showStatsAndWrapped by rememberSaveable { mutableStateOf(false) }
    var askedNotifOnPlay by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(deepLink) {
        when (val link = deepLink) {
            is MusifyDeepLink.SpotifyCallback -> {
                showProfile = false
                showSpotifyImport = true
                spotifyImportViewModel.handleAuthCallback(link.code, link.state, link.error)
                onConsumeDeepLink()
            }
            is MusifyDeepLink.ListenTogetherInvite -> {
                showProfile = false
                showListenTogether = true
                link.roomCode?.let { listenTogetherViewModel.applyDeepLinkRoomCode(it) }
                onConsumeDeepLink()
            }
            null -> Unit
        }
    }

    // Re-check POST_NOTIFICATIONS once when playback begins (never blocks audio if denied)
    LaunchedEffect(playerUi.playback.isPlaying) {
        if (playerUi.playback.isPlaying && !askedNotifOnPlay) {
            askedNotifOnPlay = true
            onEnsureNotificationPermission()
        }
    }

    val homeState by homeViewModel.uiState.collectAsState()
    val searchState by searchViewModel.uiState.collectAsState()
    val libraryState by libraryViewModel.uiState.collectAsState()

    BackHandler(
        enabled = showAccountSheet || showSpotifyImport || showListenTogether || showStatsAndWrapped ||
            showProfile || showLyrics || showQueue || showNowPlaying || showSettings ||
            (currentTab == RootTab.HOME && (homeState.selectedPlaylist != null || homeState.showTrendingHindiFull || homeState.showHistoryView)) ||
            (currentTab == RootTab.SEARCH && (searchState.relatedBaseTrack != null || searchState.selectedArtist != null || searchState.selectedPlaylist != null)) ||
            (currentTab == RootTab.LIBRARY && libraryState.activeSection != LibrarySection.OVERVIEW) ||
            currentTab != RootTab.HOME
    ) {
        when {
            showAccountSheet -> showAccountSheet = false
            showSpotifyImport -> showSpotifyImport = false
            showListenTogether -> showListenTogether = false
            showStatsAndWrapped -> showStatsAndWrapped = false
            showProfile -> showProfile = false
            showLyrics -> showLyrics = false
            showQueue -> showQueue = false
            showNowPlaying -> showNowPlaying = false
            showSettings -> showSettings = false
            currentTab == RootTab.HOME && homeState.selectedPlaylist != null -> homeViewModel.closePlaylist()
            currentTab == RootTab.HOME && homeState.showTrendingHindiFull -> homeViewModel.closeTrendingHindi()
            currentTab == RootTab.HOME && homeState.showHistoryView -> homeViewModel.closeHistoryView()
            currentTab == RootTab.SEARCH && searchState.relatedBaseTrack != null -> searchViewModel.closeRelatedTracks()
            currentTab == RootTab.SEARCH && searchState.selectedArtist != null -> searchViewModel.closeArtist()
            currentTab == RootTab.SEARCH && searchState.selectedPlaylist != null -> searchViewModel.closePlaylist()
            currentTab == RootTab.LIBRARY && libraryState.activeSection != LibrarySection.OVERVIEW -> libraryViewModel.navigateBack()
            currentTab != RootTab.HOME -> currentTab = RootTab.HOME
        }
    }

    val openRelated = { track: com.musify.domain.model.Track ->
        showNowPlaying = false
        showQueue = false
        showLyrics = false
        currentTab = RootTab.SEARCH
        searchViewModel.openRelatedTracks(track)
    }

    val navTabs = remember {
        listOf(
            MusifyNavTab(RootTab.HOME, RootTab.HOME.label, Icons.Outlined.Home),
            MusifyNavTab(RootTab.SEARCH, RootTab.SEARCH.label, Icons.Outlined.Search),
            MusifyNavTab(RootTab.LIBRARY, RootTab.LIBRARY.label, Icons.Outlined.LibraryMusic)
        )
    }
    val reduceMotion = LocalReduceMotion.current
    var isBottomBarCollapsed by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(currentTab) {
        if (currentTab != RootTab.HOME) {
            isBottomBarCollapsed = false
        }
    }

    val navInsets = WindowInsets.navigationBars.asPaddingValues()
    val floatingBarReserve = navInsets.calculateBottomPadding() + if (playerUi.playback.hasActiveTrack) 142.dp else 82.dp

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = colors.background
    ) { scaffoldPadding ->
        val stableBottomPadding = PaddingValues(
            top = scaffoldPadding.calculateTopPadding(),
            bottom = floatingBarReserve.coerceAtLeast(scaffoldPadding.calculateBottomPadding())
        )
        val tabAnimMs = if (reduceMotion) 0 else 180
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.TopCenter
        ) {
            Crossfade(
                targetState = currentTab,
                animationSpec = tween(durationMillis = tabAnimMs),
                modifier = Modifier.fillMaxSize().widthIn(max = 840.dp),
                label = "root_tab_crossfade"
            ) { tab ->
                when (tab) {
                    RootTab.HOME -> HomeScreen(
                        viewModel = homeViewModel,
                        onOpenSettings = { showSettings = true },
                        onOpenAccount = { showProfile = true },
                        onOpenRelatedTracks = openRelated,
                        bottomContentPadding = stableBottomPadding,
                        onBottomBarCollapsedChange = { isBottomBarCollapsed = it },
                        scrollToTopTrigger = homeScrollToTopTrigger
                    )
                    RootTab.SEARCH -> SearchScreen(
                        viewModel = searchViewModel,
                        bottomContentPadding = stableBottomPadding,
                        focusTrigger = searchFocusTrigger
                    )
                    RootTab.LIBRARY -> LibraryScreen(
                        viewModel = libraryViewModel,
                        onRequestAudioPermission = onRequestAudioPermission,
                        onOpenRelatedTracks = openRelated,
                        bottomContentPadding = stableBottomPadding,
                        onPickPlaylistArtwork = onPickPlaylistArtwork
                    )
                }
            }

            MusifyCollapsibleBottomBar(
                tabs = navTabs,
                selected = currentTab,
                onSelect = {
                    isBottomBarCollapsed = false
                    currentTab = it
                },
                onReselect = { tab ->
                    isBottomBarCollapsed = false
                    when (tab) {
                        RootTab.HOME -> {
                            when {
                                homeState.selectedPlaylist != null -> homeViewModel.closePlaylist()
                                homeState.showTrendingHindiFull -> homeViewModel.closeTrendingHindi()
                                homeState.showHistoryView -> homeViewModel.closeHistoryView()
                                else -> homeScrollToTopTrigger++
                            }
                        }
                        RootTab.SEARCH -> {
                            when {
                                searchState.relatedBaseTrack != null -> searchViewModel.closeRelatedTracks()
                                searchState.selectedArtist != null -> searchViewModel.closeArtist()
                                searchState.selectedPlaylist != null -> searchViewModel.closePlaylist()
                                else -> searchFocusTrigger++
                            }
                        }
                        RootTab.LIBRARY -> Unit
                    }
                },
                onLongPress = { tab ->
                    if (tab == RootTab.SEARCH || isBottomBarCollapsed) {
                        showNowPlaying = false
                        showQueue = false
                        showLyrics = false
                        showSettings = false
                        showProfile = false
                        showAccountSheet = false
                        searchViewModel.closeRelatedTracks()
                        searchViewModel.closeArtist()
                        searchViewModel.closePlaylist()
                        isBottomBarCollapsed = false
                        currentTab = RootTab.SEARCH
                        searchFocusTrigger++
                    }
                },
                isCollapsed = isBottomBarCollapsed,
                hasActiveTrack = playerUi.playback.hasActiveTrack,
                onExpandRequest = { isBottomBarCollapsed = false },
                miniPlayerContent = { compact, miniModifier ->
                    MiniPlayerBar(
                        playback = playerUi.playback,
                        onOpenNowPlaying = { showNowPlaying = true },
                        onTogglePlayPause = playerViewModel::togglePlayPause,
                        onSkipPrevious = playerViewModel::skipPrevious,
                        onSkipNext = playerViewModel::skipNext,
                        compact = compact,
                        applyOuterPadding = false,
                        modifier = miniModifier
                    )
                },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .widthIn(max = 840.dp)
            )
        }
    }

    val overlayDur = if (reduceMotion) 0 else MusifyMotion.StandardDurationMs
    val overlaySpring = spring<IntOffset>(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = Spring.StiffnessMediumLow
    )
    AnimatedVisibility(
        visible = showNowPlaying,
        enter = slideInVertically(if (reduceMotion) tween(0) else overlaySpring) { it } + fadeIn(tween(overlayDur)),
        exit = slideOutVertically(if (reduceMotion) tween(0) else overlaySpring) { it } + fadeOut(tween(overlayDur))
    ) {
        val ctx = LocalContext.current
        NowPlayingScreen(
            viewModel = playerViewModel,
            onCollapse = { showNowPlaying = false },
            onOpenQueue = { showQueue = true },
            onOpenLyrics = { showLyrics = true },
            onOpenRelatedTracks = openRelated,
            onShareTrack = { shareTrack ->
                val text = buildString {
                    append("${shareTrack.displayTitle} — ${shareTrack.artistName}")
                    shareTrack.externalStoreUrl?.takeIf { it.isNotBlank() }?.let { append("\n$it") }
                }
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, text)
                }
                runCatching { ctx.startActivity(Intent.createChooser(shareIntent, "Share song")) }
            }
        )
    }

    AnimatedVisibility(
        visible = showLyrics,
        enter = slideInVertically(if (reduceMotion) tween(0) else overlaySpring) { it } + fadeIn(tween(overlayDur)),
        exit = slideOutVertically(if (reduceMotion) tween(0) else overlaySpring) { it } + fadeOut(tween(overlayDur))
    ) {
        LyricsScreen(
            viewModel = lyricsViewModel,
            onClose = { showLyrics = false },
            onOpenQueue = { showQueue = true },
            onOpenMoreOptions = { playerViewModel.setShowOptionsSheet(true) }
        )
    }

    AnimatedVisibility(
        visible = showQueue,
        enter = slideInVertically(tween(overlayDur, easing = FastOutSlowInEasing)) { it } + fadeIn(tween(overlayDur)),
        exit = slideOutVertically(tween(overlayDur, easing = FastOutSlowInEasing)) { it } + fadeOut(tween(overlayDur))
    ) {
        QueueScreen(
            viewModel = playerViewModel,
            onClose = { showQueue = false }
        )
    }

    AnimatedVisibility(
        visible = showSettings,
        enter = slideInHorizontally(tween(overlayDur, easing = FastOutSlowInEasing)) { it / 6 } + fadeIn(tween(overlayDur)),
        exit = slideOutHorizontally(tween(overlayDur, easing = FastOutSlowInEasing)) { it / 6 } + fadeOut(tween(overlayDur))
    ) {
        SettingsScreen(
            viewModel = settingsViewModel,
            appVersion = BuildConfig.VERSION_NAME,
            onBack = { showSettings = false }
        )
    }

    AnimatedVisibility(
        visible = showProfile,
        enter = slideInHorizontally(tween(overlayDur, easing = FastOutSlowInEasing)) { it / 6 } + fadeIn(tween(overlayDur)),
        exit = slideOutHorizontally(tween(overlayDur, easing = FastOutSlowInEasing)) { it / 6 } + fadeOut(tween(overlayDur))
    ) {
        ProfileScreen(
            viewModel = settingsViewModel,
            onBack = { showProfile = false },
            onOpenAuth = { showAccountSheet = true },
            onOpenLikedSongs = {
                showProfile = false
                currentTab = RootTab.LIBRARY
                libraryViewModel.openSection(LibrarySection.LIKED)
            },
            onOpenPlaylists = {
                showProfile = false
                currentTab = RootTab.LIBRARY
                libraryViewModel.openSection(LibrarySection.OVERVIEW)
            },
            onOpenDownloads = {
                showProfile = false
                currentTab = RootTab.LIBRARY
                libraryViewModel.openSection(LibrarySection.DOWNLOADS)
            },
            onOpenStatsAndWrapped = { showStatsAndWrapped = true },
            onOpenSpotifyImport = { showSpotifyImport = true },
            onOpenListenTogether = { showListenTogether = true }
        )
    }

    val rootCtx = LocalContext.current
    AnimatedVisibility(
        visible = showStatsAndWrapped,
        enter = slideInHorizontally(tween(overlayDur, easing = FastOutSlowInEasing)) { it / 6 } + fadeIn(tween(overlayDur)),
        exit = slideOutHorizontally(tween(overlayDur, easing = FastOutSlowInEasing)) { it / 6 } + fadeOut(tween(overlayDur))
    ) {
        StatsAndWrappedScreen(
            viewModel = statsAndWrappedViewModel,
            onBack = { showStatsAndWrapped = false },
            onShareSummaryCard = { summary -> WrappedCardSharer.shareSummaryCard(rootCtx, summary) }
        )
    }

    AnimatedVisibility(
        visible = showSpotifyImport,
        enter = slideInHorizontally(tween(overlayDur, easing = FastOutSlowInEasing)) { it / 6 } + fadeIn(tween(overlayDur)),
        exit = slideOutHorizontally(tween(overlayDur, easing = FastOutSlowInEasing)) { it / 6 } + fadeOut(tween(overlayDur))
    ) {
        SpotifyImportScreen(
            viewModel = spotifyImportViewModel,
            onBack = { showSpotifyImport = false },
            onOpenBrowser = { url ->
                val uri = Uri.parse(url)
                if (uri.scheme.equals("https", ignoreCase = true)) {
                    runCatching { rootCtx.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                }
            },
            onOpenLibrary = {
                showSpotifyImport = false
                showProfile = false
                currentTab = RootTab.LIBRARY
                libraryViewModel.openSection(LibrarySection.OVERVIEW)
            }
        )
    }

    AnimatedVisibility(
        visible = showListenTogether,
        enter = slideInHorizontally(tween(overlayDur, easing = FastOutSlowInEasing)) { it / 6 } + fadeIn(tween(overlayDur)),
        exit = slideOutHorizontally(tween(overlayDur, easing = FastOutSlowInEasing)) { it / 6 } + fadeOut(tween(overlayDur))
    ) {
        ListenTogetherScreen(
            viewModel = listenTogetherViewModel,
            onBack = { showListenTogether = false },
            onShareInvite = { text ->
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, text)
                }
                runCatching { rootCtx.startActivity(Intent.createChooser(shareIntent, "Share Listen Together room")) }
            }
        )
    }

    AnimatedVisibility(
        visible = showAccountSheet,
        enter = slideInVertically(tween(overlayDur, easing = FastOutSlowInEasing)) { it } + fadeIn(tween(overlayDur)),
        exit = slideOutVertically(tween(overlayDur, easing = FastOutSlowInEasing)) { it } + fadeOut(tween(overlayDur))
    ) {
        AccountAuthScreen(
            viewModel = settingsViewModel,
            onDismiss = { showAccountSheet = false }
        )
    }
}
