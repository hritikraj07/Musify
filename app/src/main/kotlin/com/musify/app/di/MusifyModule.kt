package com.musify.app.di

import com.musify.app.BuildConfig
import com.musify.data.local.CatalogCacheStore
import com.musify.data.local.LocalAccountStore
import com.musify.data.local.LyricsCacheStore
import com.musify.data.local.PlaybackSessionStore
import com.musify.data.local.SettingsStore
import com.musify.data.local.SpotifyTokenStore
import com.musify.data.playback.AudioSourceResolverImpl
import com.musify.data.remote.archive.InternetArchiveMusicProvider
import com.musify.data.remote.audius.AudiusMusicProvider
import com.musify.data.remote.auth.EmailOtpAuthClient
import com.musify.data.remote.ccmixter.CcMixterMusicProvider
import com.musify.data.remote.createMusifyDownloadHttpClient
import com.musify.data.remote.createMusifyHttpClient
import com.musify.data.remote.createMusifyWebSocketHttpClient
import com.musify.data.remote.charts.IndiaChartsProvider
import com.musify.data.remote.custom.AuthorizedCustomCatalogProvider
import com.musify.data.remote.discogs.DiscogsMetadataProvider
import com.musify.data.remote.freetouse.FreeToUseMusicProvider
import com.musify.data.remote.itunes.ItunesIndianCatalogProvider
import com.musify.data.remote.jamendo.JamendoMusicProvider
import com.musify.data.remote.lyrics.LrclibProvider
import com.musify.data.remote.lyrics.LyricsOvHProvider
import com.musify.data.remote.lyrics.MusixmatchProvider
import com.musify.data.remote.lyrics.YouLyPlusProvider
import com.musify.data.remote.metabrainz.ListenBrainzDiscoveryProvider
import com.musify.data.remote.metabrainz.MusicBrainzMetadataProvider
import com.musify.data.remote.radiobrowser.RadioBrowserProvider
import com.musify.data.remote.spotify.SpotifyImportRepositoryImpl
import com.musify.data.remote.spotify.SpotifyPkceClient
import com.musify.data.remote.spotify.SpotifyPlaylistImporter
import com.musify.data.remote.sync.KtorListenTogetherClient
import com.musify.data.remote.youtube.YouTubeDataApiSearchProvider
import com.musify.data.remote.ytmusic.YouTubeMusicCatalogProvider
import com.musify.data.repository.AccountAndEntitlementRepositoryImpl
import com.musify.data.repository.LyricsRepositoryImpl
import com.musify.data.repository.MusicCatalogRepositoryImpl
import com.musify.data.repository.PlaybackControllerImpl
import com.musify.data.repository.SettingsRepositoryImpl
import com.musify.data.source.MusicSourceManager
import com.musify.domain.dedup.TrackDeduplicator
import com.musify.domain.recommendation.RecommendationEngine
import com.musify.domain.provider.AudioSourceResolver
import com.musify.domain.provider.ConnectivityStatusProvider
import com.musify.domain.provider.LocalMusicProvider
import com.musify.domain.provider.LyricsProvider
import com.musify.domain.provider.MetadataProvider
import com.musify.domain.provider.PlaybackEngine
import com.musify.domain.provider.PlaybackStreamProvider
import com.musify.domain.provider.SearchProvider
import com.musify.domain.repository.AccountAndEntitlementRepository
import com.musify.domain.repository.DownloadRepository
import com.musify.domain.repository.LibraryRepository
import com.musify.domain.repository.ListenTogetherClient
import com.musify.domain.repository.ListeningTelemetryRepository
import com.musify.domain.repository.LyricsRepository
import com.musify.domain.repository.MusicCatalogRepository
import com.musify.domain.repository.PlaybackController
import com.musify.domain.repository.SettingsRepository
import com.musify.domain.repository.SpotifyImportRepository
import com.musify.feature.home.HomeViewModel
import com.musify.feature.library.LibraryViewModel
import com.musify.feature.lyrics.LyricsViewModel
import com.musify.feature.player.PlayerViewModel
import com.musify.feature.search.SearchViewModel
import com.musify.feature.settings.ListenTogetherViewModel
import com.musify.feature.settings.SettingsViewModel
import com.musify.feature.settings.SpotifyImportViewModel
import com.musify.feature.settings.StatsAndWrappedViewModel
import com.musify.platform.android.db.MusifyDatabase
import com.musify.platform.android.db.RoomLibraryRepository
import com.musify.platform.android.db.RoomListeningTelemetryRepository
import com.musify.platform.android.downloads.AndroidDownloadRepository
import com.musify.platform.android.mediastore.MediaStoreLocalMusicProvider
import com.musify.platform.android.network.AndroidConnectivityMonitor
import com.musify.platform.android.playback.Media3PlaybackEngine
import com.musify.platform.android.storage.AndroidSpotifyTokenStore
import com.musify.platform.android.storage.DataStorePlaybackSessionStore
import com.musify.platform.android.storage.DataStoreSettingsStore
import com.musify.platform.android.storage.KeystoreBackedAccountStore
import com.musify.platform.android.storage.RoomCatalogCacheStore
import com.musify.platform.android.storage.RoomLyricsCacheStore
import io.ktor.client.HttpClient
import java.util.TimeZone
import org.koin.android.ext.koin.androidContext
import org.koin.core.qualifier.named
import org.koin.dsl.module

val musifyAppModule = module {
    single<HttpClient> { createMusifyHttpClient() }
    single<HttpClient>(named("download")) { createMusifyDownloadHttpClient() }
    single<HttpClient>(named("websocket")) { createMusifyWebSocketHttpClient() }

    single { MusifyDatabase.create(androidContext()) }
    single<ListeningTelemetryRepository> { RoomListeningTelemetryRepository(get()) }
    single<LibraryRepository> { RoomLibraryRepository(get(), get()) }
    single<CatalogCacheStore> { RoomCatalogCacheStore(androidContext(), get()) }
    single<LyricsCacheStore> { RoomLyricsCacheStore(get()) }
    single<DownloadRepository> {
        AndroidDownloadRepository(
            context = androidContext(),
            httpClient = get<HttpClient>(named("download")),
            db = get<MusifyDatabase>(),
            sourceResolverProvider = { runCatching { get<AudioSourceResolver>() }.getOrNull() },
            libraryRepositoryProvider = { runCatching { get<LibraryRepository>() }.getOrNull() }
        )
    }
    single<PlaybackSessionStore> { DataStorePlaybackSessionStore(androidContext()) }
    single<SettingsStore> {
        DataStoreSettingsStore(
            context = androidContext(),
            defaultJamendoClientId = BuildConfig.JAMENDO_CLIENT_ID,
            defaultAudiusApiKey = BuildConfig.AUDIUS_API_KEY,
            defaultMusixmatchApiKey = BuildConfig.MUSIXMATCH_API_KEY,
            defaultYouLyPlusBaseUrl = BuildConfig.YOULYPLUS_BASE_URL,
            defaultDiscogsToken = BuildConfig.DISCOGS_TOKEN,
            defaultYoutubeApiKey = BuildConfig.YOUTUBE_API_KEY
        )
    }
    single<LocalAccountStore> { KeystoreBackedAccountStore(androidContext()) }
    single<ConnectivityStatusProvider> { AndroidConnectivityMonitor(androidContext()) }
    single<LocalMusicProvider> { MediaStoreLocalMusicProvider(androidContext()) }
    single<PlaybackEngine> { Media3PlaybackEngine(androidContext()) }

    single { ItunesIndianCatalogProvider(get()) }
    single { InternetArchiveMusicProvider(get()) }
    single { FreeToUseMusicProvider(get()) }
    single { CcMixterMusicProvider(get()) }
    single { MusicBrainzMetadataProvider(get()) }
    single { ListenBrainzDiscoveryProvider(get()) }
    single { RadioBrowserProvider(get()) }
    single {
        val settingsStore: SettingsStore = get()
        DiscogsMetadataProvider(
            httpClient = get(),
            tokenProvider = { settingsStore.settings.value.discogsToken }
        )
    }
    single { YouTubeMusicCatalogProvider(get()) }
    single {
        AuthorizedCustomCatalogProvider(
            httpClient = get(),
            baseUrlProvider = { BuildConfig.AUDIO_API_BASE_URL },
            apiKeyProvider = { BuildConfig.AUDIO_API_KEY }
        )
    }
    single {
        val settingsStore: SettingsStore = get()
        YouTubeDataApiSearchProvider(
            httpClient = get(),
            apiKeyProvider = { settingsStore.settings.value.youtubeApiKey }
        )
    }
    single { IndiaChartsProvider(get()) }
    single {
        val settingsStore: SettingsStore = get()
        AudiusMusicProvider(
            httpClient = get(),
            apiKeyProvider = { settingsStore.settings.value.audiusApiKey }
        )
    }
    single {
        val settingsStore: SettingsStore = get()
        JamendoMusicProvider(
            httpClient = get(),
            clientIdProvider = { settingsStore.settings.value.jamendoClientId }
        )
    }
    single { LyricsOvHProvider(get()) }
    single { LrclibProvider(httpClient = get(), fallbackPlainProvider = get<LyricsOvHProvider>()) }
    single {
        val settingsStore: SettingsStore = get()
        YouLyPlusProvider(
            httpClient = get(),
            baseUrlProvider = { settingsStore.settings.value.youlyPlusBaseUrl }
        )
    }
    single {
        val settingsStore: SettingsStore = get()
        MusixmatchProvider(
            httpClient = get(),
            apiKeyProvider = { settingsStore.settings.value.musixmatchApiKey }
        )
    }
    single<LyricsProvider> { get<YouLyPlusProvider>() }
    single { EmailOtpAuthClient(get(), { BuildConfig.AUTH_BACKEND_BASE_URL }) }

    single<List<SearchProvider>>(named("searchProviders")) {
        listOf(
            get<AuthorizedCustomCatalogProvider>(),
            get<AudiusMusicProvider>(),
            get<JamendoMusicProvider>(),
            get<FreeToUseMusicProvider>(),
            get<CcMixterMusicProvider>(),
            get<InternetArchiveMusicProvider>(),
            get<YouTubeMusicCatalogProvider>(),
            get<ItunesIndianCatalogProvider>()
        )
    }
    single<List<MetadataProvider>>(named("metadataProviders")) {
        listOf(
            get<AudiusMusicProvider>(),
            get<JamendoMusicProvider>(),
            get<FreeToUseMusicProvider>(),
            get<CcMixterMusicProvider>(),
            get<InternetArchiveMusicProvider>(),
            get<YouTubeMusicCatalogProvider>(),
            get<ItunesIndianCatalogProvider>()
        )
    }
    single<List<PlaybackStreamProvider>>(named("streamProviders")) {
        listOf(
            get<AuthorizedCustomCatalogProvider>(),
            get<AudiusMusicProvider>(),
            get<JamendoMusicProvider>(),
            get<FreeToUseMusicProvider>(),
            get<CcMixterMusicProvider>(),
            get<InternetArchiveMusicProvider>(),
            get<ItunesIndianCatalogProvider>()
        )
    }

    single { TrackDeduplicator() }
    single { RecommendationEngine(get()) }
    single {
        MusicSourceManager(
            catalogSearchProviders = get(named("searchProviders")),
            audioStreamProviders = get(named("streamProviders")),
            metadataEnrichers = listOf(
                get<MusicBrainzMetadataProvider>(),
                get<DiscogsMetadataProvider>()
            ),
            artworkProviders = listOf(get<MusicBrainzMetadataProvider>()),
            lyricsProviders = listOf(
                get<YouLyPlusProvider>(),
                get<MusixmatchProvider>(),
                get<LrclibProvider>(),
                get<LyricsOvHProvider>()
            ),
            recommendationProviders = listOf(get<ListenBrainzDiscoveryProvider>()),
            radioStationProviders = listOf(get<RadioBrowserProvider>())
        )
    }

    single<MusicCatalogRepository> {
        MusicCatalogRepositoryImpl(
            searchProviders = get(named("searchProviders")),
            metadataProviders = get(named("metadataProviders")),
            localMusicProvider = get(),
            libraryRepository = get(),
            catalogCacheStore = get(),
            playbackSessionStore = get(),
            connectivityStatusProvider = get(),
            deduplicator = get(),
            recommendationEngine = get(),
            listeningTelemetry = get(),
            youtubeMusicProvider = get(),
            indiaChartsProvider = get(),
            sourceManager = get()
        )
    }

    single<LyricsRepository> {
        LyricsRepositoryImpl(
            lyricsProvider = get<YouLyPlusProvider>(),
            connectivityStatusProvider = get(),
            lyricsCacheStore = get(),
            secondaryProviders = listOf(
                get<MusixmatchProvider>(),
                get<LrclibProvider>()
            )
        )
    }
    single<AccountAndEntitlementRepository> { AccountAndEntitlementRepositoryImpl(get(), get()) }
    single<SettingsRepository> { SettingsRepositoryImpl(get(), get()) }

    single<AudioSourceResolver> {
        AudioSourceResolverImpl(
            streamProviders = get(named("streamProviders")),
            fullTrackSearchProviders = listOf(
                get<AuthorizedCustomCatalogProvider>(),
                get<AudiusMusicProvider>(),
                get<JamendoMusicProvider>(),
                get<FreeToUseMusicProvider>(),
                get<CcMixterMusicProvider>(),
                get<InternetArchiveMusicProvider>()
            ),
            downloadRepository = get(),
            localMusicProvider = get(),
            previewFallbackSearchProvider = get<ItunesIndianCatalogProvider>(),
            metadataEnrichers = listOf(
                get<MusicBrainzMetadataProvider>(),
                get<DiscogsMetadataProvider>()
            ),
            youtubeEmbedResolver = null
        )
    }

    single<PlaybackController> {
        PlaybackControllerImpl(
            engine = get(),
            streamProviders = get(named("streamProviders")),
            libraryRepository = get(),
            sessionStore = get(),
            settingsStore = get(),
            downloadRepository = get(),
            fullTrackSearchProviders = listOf(
                get<AuthorizedCustomCatalogProvider>(),
                get<AudiusMusicProvider>(),
                get<JamendoMusicProvider>(),
                get<FreeToUseMusicProvider>(),
                get<CcMixterMusicProvider>(),
                get<InternetArchiveMusicProvider>()
            ),
            localMusicProvider = get(),
            previewFallbackSearchProvider = get<ItunesIndianCatalogProvider>(),
            listeningTelemetry = get(),
            radioCandidatesProvider = { seed ->
                val catalog = get<MusicCatalogRepository>()
                val related = catalog.getRelatedTracks(seed, limit = 18).getOrNull().orEmpty()
                if (related.size >= 4) {
                    related
                } else {
                    val lang = seed.language?.takeIf { it.isNotBlank() } ?: "Hindi"
                    val fallback = catalog.search("$lang songs", limit = 16).getOrNull()?.tracks.orEmpty()
                    (related + fallback).distinctBy { it.id }
                }
            },
            recommendationEngine = get(),
            sourceResolver = get(),
            connectivityStatusProvider = get()
        )
    }

    single<SpotifyTokenStore> { AndroidSpotifyTokenStore(androidContext()) }
    single {
        SpotifyPkceClient(
            httpClient = get(),
            clientIdProvider = { BuildConfig.SPOTIFY_CLIENT_ID }
        )
    }
    single {
        SpotifyPlaylistImporter(
            searchProviders = get(named("searchProviders")),
            libraryRepository = get()
        )
    }
    single<SpotifyImportRepository> {
        SpotifyImportRepositoryImpl(
            client = get(),
            importer = get(),
            tokenStore = get()
        )
    }
    single<ListenTogetherClient> {
        KtorListenTogetherClient(
            httpClient = get(named("websocket")),
            defaultBaseUrlProvider = {
                BuildConfig.SYNC_BACKEND_BASE_URL.ifBlank { BuildConfig.AUTH_BACKEND_BASE_URL }
            }
        )
    }

    single {
        val ytProvider = get<YouTubeDataApiSearchProvider>()
        HomeViewModel(
            catalogRepository = get(),
            libraryRepository = get(),
            playbackController = get(),
            accountRepository = get(),
            connectivityStatusProvider = get(),
            downloadRepository = get(),
            youtubeHomeLoader = { force -> ytProvider.loadTrendingHomeFeed(force) }
        )
    }
    single { SearchViewModel(get(), get(), get(), get(), get()) }
    single { LibraryViewModel(get(), get(), get(), get()) }
    single { PlayerViewModel(get(), get(), get(), get()) }
    single { LyricsViewModel(get(), get(), get(), get(), get()) }
    single { SettingsViewModel(get(), get(), get()) }
    single { SpotifyImportViewModel(get()) }
    single { ListenTogetherViewModel(get(), get(), get(), get()) }
    single {
        StatsAndWrappedViewModel(
            telemetryRepository = get(),
            timezoneOffsetMinutesProvider = {
                TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60_000
            }
        )
    }
}
