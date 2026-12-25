package com.musify.platform.ios

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.ComposeUIViewController
import com.musify.data.remote.archive.InternetArchiveMusicProvider
import com.musify.data.remote.audius.AudiusMusicProvider
import com.musify.data.remote.auth.EmailOtpAuthClient
import com.musify.data.remote.createMusifyHttpClient
import com.musify.data.remote.charts.IndiaChartsProvider
import com.musify.data.remote.itunes.ItunesIndianCatalogProvider
import com.musify.data.remote.jamendo.JamendoMusicProvider
import com.musify.data.remote.lyrics.LrclibProvider
import com.musify.data.remote.lyrics.LyricsOvHProvider
import com.musify.data.remote.lyrics.MusixmatchProvider
import com.musify.data.remote.lyrics.YouLyPlusProvider
import com.musify.data.remote.ytmusic.YouTubeMusicCatalogProvider
import com.musify.data.repository.AccountAndEntitlementRepositoryImpl
import com.musify.data.repository.LyricsRepositoryImpl
import com.musify.data.repository.MusicCatalogRepositoryImpl
import com.musify.data.repository.PlaybackControllerImpl
import com.musify.data.repository.SettingsRepositoryImpl
import com.musify.designsystem.theme.MusifyMotion
import com.musify.designsystem.theme.MusifyNavTab
import com.musify.designsystem.theme.MusifySlidingNavBar
import com.musify.designsystem.theme.MusifyTheme
import com.musify.designsystem.theme.MusifyThemeTokens
import com.musify.domain.model.Track
import com.musify.feature.home.HomeScreen
import com.musify.feature.home.HomeViewModel
import com.musify.feature.library.LibraryScreen
import com.musify.feature.library.LibraryViewModel
import com.musify.feature.lyrics.LyricsScreen
import com.musify.feature.lyrics.LyricsViewModel
import com.musify.feature.player.MiniPlayerBar
import com.musify.feature.player.NowPlayingScreen
import com.musify.feature.player.PlayerViewModel
import com.musify.feature.player.QueueScreen
import com.musify.feature.search.SearchScreen
import com.musify.feature.search.SearchViewModel
import com.musify.feature.settings.AccountAuthScreen
import com.musify.feature.settings.ProfileScreen
import com.musify.feature.settings.SettingsScreen
import com.musify.feature.settings.SettingsViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import platform.Foundation.NSBundle
import platform.UIKit.UIViewController

private enum class IosTab(val label: String) {
    HOME("Home"),
    SEARCH("Search"),
    LIBRARY("Library")
}

object IosAppBootstrap {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var stores: IosUserDefaultsStores
    private lateinit var settingsRepo: SettingsRepositoryImpl
    private lateinit var playbackController: PlaybackControllerImpl
    private lateinit var homeVm: HomeViewModel
    private lateinit var searchVm: SearchViewModel
    private lateinit var libraryVm: LibraryViewModel
    private lateinit var playerVm: PlayerViewModel
    private lateinit var lyricsVm: LyricsViewModel
    private lateinit var settingsVm: SettingsViewModel

    fun initialize(audioDriver: NativeIosAudioDriver): IosPlaybackEngine {
        stores = IosUserDefaultsStores()
        val infoDict = NSBundle.mainBundle.infoDictionary
        val jamendoId = (infoDict?.get("JAMENDO_CLIENT_ID") as? String).orEmpty()
        val audiusKey = (infoDict?.get("AUDIUS_API_KEY") as? String).orEmpty()
        val musixmatchKey = (infoDict?.get("MUSIXMATCH_API_KEY") as? String).orEmpty()
        val youlyBaseUrl = (infoDict?.get("YOULYPLUS_BASE_URL") as? String).orEmpty()
        val authBaseUrl = (infoDict?.get("AUTH_BACKEND_BASE_URL") as? String).orEmpty()

        val httpClient = createMusifyHttpClient()
        val ytm = YouTubeMusicCatalogProvider(httpClient)
        val indiaCharts = IndiaChartsProvider(httpClient)
        val itunes = ItunesIndianCatalogProvider(httpClient)
        val archive = InternetArchiveMusicProvider(httpClient)
        val audius = AudiusMusicProvider(httpClient, apiKeyProvider = {
            stores.settings.value.audiusApiKey.ifBlank { audiusKey }
        })
        val jamendo = JamendoMusicProvider(httpClient, clientIdProvider = {
            stores.settings.value.jamendoClientId.ifBlank { jamendoId }
        })
        val lyricsOvh = LyricsOvHProvider(httpClient)
        val lrclib = LrclibProvider(httpClient, fallbackPlainProvider = lyricsOvh)
        val youlyPlus = YouLyPlusProvider(
            httpClient = httpClient,
            baseUrlProvider = { stores.settings.value.youlyPlusBaseUrl.ifBlank { youlyBaseUrl } }
        )
        val musixmatch = MusixmatchProvider(
            httpClient = httpClient,
            apiKeyProvider = { stores.settings.value.musixmatchApiKey.ifBlank { musixmatchKey } }
        )
        val libraryRepo = IosLibraryRepository()
        val authClient = EmailOtpAuthClient(httpClient) { authBaseUrl }
        val accountRepo = AccountAndEntitlementRepositoryImpl(stores, authClient)
        settingsRepo = SettingsRepositoryImpl(stores, stores)

        val engine = IosPlaybackEngine(audioDriver)
        val providersSearch = listOf(ytm, itunes, audius, jamendo, archive)
        val fullProviders = listOf(audius, jamendo, archive)
        val catalogRepo = MusicCatalogRepositoryImpl(
            searchProviders = providersSearch,
            metadataProviders = providersSearch,
            localMusicProvider = stores,
            libraryRepository = libraryRepo,
            catalogCacheStore = stores,
            playbackSessionStore = stores,
            connectivityStatusProvider = stores,
            youtubeMusicProvider = ytm,
            indiaChartsProvider = indiaCharts
        )
        val lyricsRepo = LyricsRepositoryImpl(
            lyricsProvider = youlyPlus,
            connectivityStatusProvider = stores,
            secondaryProviders = listOf(musixmatch, lrclib)
        )

        playbackController = PlaybackControllerImpl(
            engine = engine,
            streamProviders = listOf(audius, jamendo, archive, itunes),
            libraryRepository = libraryRepo,
            sessionStore = stores,
            settingsStore = stores,
            fullTrackSearchProviders = fullProviders,
            localMusicProvider = stores,
            previewFallbackSearchProvider = itunes
        )

        homeVm = HomeViewModel(catalogRepo, libraryRepo, playbackController, accountRepo, stores)
        searchVm = SearchViewModel(catalogRepo, libraryRepo, playbackController, stores)
        libraryVm = LibraryViewModel(libraryRepo, catalogRepo, playbackController)
        playerVm = PlayerViewModel(playbackController, libraryRepo)
        lyricsVm = LyricsViewModel(playbackController, lyricsRepo, libraryRepo, settingsRepo)
        settingsVm = SettingsViewModel(settingsRepo, libraryRepo, accountRepo)

        scope.launch { playbackController.restorePreviousSessionIfEnabled() }
        return engine
    }

    internal fun rootViewController(): UIViewController = ComposeUIViewController {
        val settings by settingsRepo.settings.collectAsState()
        val playerUi by playerVm.uiState.collectAsState()

        var tab by remember { mutableStateOf(IosTab.HOME) }
        var showNowPlaying by remember { mutableStateOf(false) }
        var showQueue by remember { mutableStateOf(false) }
        var showLyrics by remember { mutableStateOf(false) }
        var showSettings by remember { mutableStateOf(false) }
        var showProfile by remember { mutableStateOf(false) }
        var showAccount by remember { mutableStateOf(false) }

        val openRelated = { track: Track ->
            showNowPlaying = false
            showQueue = false
            showLyrics = false
            tab = IosTab.SEARCH
            searchVm.openRelatedTracks(track)
        }

        MusifyTheme(themeMode = settings.themeMode) {
            val colors = MusifyThemeTokens.colors
            val navTabs = remember {
                listOf(
                    MusifyNavTab(IosTab.HOME, IosTab.HOME.label, Icons.Outlined.Home),
                    MusifyNavTab(IosTab.SEARCH, IosTab.SEARCH.label, Icons.Outlined.Search),
                    MusifyNavTab(IosTab.LIBRARY, IosTab.LIBRARY.label, Icons.Outlined.LibraryMusic)
                )
            }
            Scaffold(
                modifier = Modifier.fillMaxSize(),
                containerColor = colors.background,
                bottomBar = {
                    Column {
                        AnimatedVisibility(
                            visible = playerUi.playback.hasActiveTrack,
                            enter = slideInVertically(tween(MusifyMotion.StandardDurationMs)) { it } +
                                fadeIn(tween(MusifyMotion.QuickDurationMs)),
                            exit = slideOutVertically(tween(MusifyMotion.StandardDurationMs)) { it } +
                                fadeOut(tween(MusifyMotion.QuickDurationMs))
                        ) {
                            MiniPlayerBar(
                                playback = playerUi.playback,
                                onOpenNowPlaying = { showNowPlaying = true },
                                onTogglePlayPause = playerVm::togglePlayPause,
                                onSkipPrevious = playerVm::skipPrevious,
                                onSkipNext = playerVm::skipNext
                            )
                        }
                        MusifySlidingNavBar(
                            tabs = navTabs,
                            selected = tab,
                            onSelect = { tab = it }
                        )
                    }
                }
            ) { innerPadding ->
                AnimatedContent(
                    targetState = tab,
                    transitionSpec = {
                        fadeIn(tween(MusifyMotion.StandardDurationMs, easing = FastOutSlowInEasing))
                            .togetherWith(fadeOut(tween(MusifyMotion.QuickDurationMs)))
                    },
                    label = "ios_tab_transition"
                ) { activeTab ->
                    when (activeTab) {
                        IosTab.HOME -> HomeScreen(
                            viewModel = homeVm,
                            onOpenSettings = { showSettings = true },
                            onOpenAccount = { showProfile = true },
                            onOpenRelatedTracks = openRelated,
                            bottomContentPadding = innerPadding
                        )
                        IosTab.SEARCH -> SearchScreen(
                            viewModel = searchVm,
                            bottomContentPadding = innerPadding
                        )
                        IosTab.LIBRARY -> LibraryScreen(
                            viewModel = libraryVm,
                            onRequestAudioPermission = {},
                            onOpenRelatedTracks = openRelated,
                            bottomContentPadding = innerPadding
                        )
                    }
                }
            }

            AnimatedVisibility(
                visible = showNowPlaying,
                enter = slideInVertically { it } + fadeIn(),
                exit = slideOutVertically { it } + fadeOut()
            ) {
                NowPlayingScreen(
                    viewModel = playerVm,
                    onCollapse = { showNowPlaying = false },
                    onOpenQueue = { showQueue = true },
                    onOpenLyrics = { showLyrics = true },
                    onOpenRelatedTracks = openRelated
                )
            }
            AnimatedVisibility(
                visible = showLyrics,
                enter = slideInVertically { it } + fadeIn(),
                exit = slideOutVertically { it } + fadeOut()
            ) {
                LyricsScreen(
                    viewModel = lyricsVm,
                    onClose = { showLyrics = false },
                    onOpenQueue = { showQueue = true },
                    onOpenMoreOptions = { playerVm.setShowOptionsSheet(true) }
                )
            }
            AnimatedVisibility(
                visible = showQueue,
                enter = slideInVertically { it } + fadeIn(),
                exit = slideOutVertically { it } + fadeOut()
            ) {
                QueueScreen(viewModel = playerVm, onClose = { showQueue = false })
            }
            AnimatedVisibility(
                visible = showSettings,
                enter = fadeIn(),
                exit = fadeOut()
            ) {
                SettingsScreen(
                    viewModel = settingsVm,
                    appVersion = "1.0.0",
                    onBack = { showSettings = false }
                )
            }
            AnimatedVisibility(
                visible = showProfile,
                enter = fadeIn(),
                exit = fadeOut()
            ) {
                ProfileScreen(
                    viewModel = settingsVm,
                    onBack = { showProfile = false },
                    onOpenAuth = { showAccount = true },
                    onOpenLikedSongs = {
                        showProfile = false
                        tab = IosTab.LIBRARY
                        libraryVm.openSection(com.musify.feature.library.LibrarySection.LIKED)
                    },
                    onOpenPlaylists = {
                        showProfile = false
                        tab = IosTab.LIBRARY
                        libraryVm.openSection(com.musify.feature.library.LibrarySection.OVERVIEW)
                    },
                    onOpenDownloads = {
                        showProfile = false
                        tab = IosTab.LIBRARY
                        libraryVm.openSection(com.musify.feature.library.LibrarySection.DOWNLOADS)
                    }
                )
            }
            AnimatedVisibility(
                visible = showAccount,
                enter = slideInVertically { it } + fadeIn(),
                exit = slideOutVertically { it } + fadeOut()
            ) {
                AccountAuthScreen(
                    viewModel = settingsVm,
                    onDismiss = { showAccount = false }
                )
            }
        }
    }
}

fun MainViewController(): UIViewController = IosAppBootstrap.rootViewController()
