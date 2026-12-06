# Graph Report - AuraAmp  (2026-12-06)

## Corpus Check
- 282 files · ~223,986 words
- Verdict: corpus is large enough that graph structure adds value.
- Unclassified: 41 file(s) not represented in the graph (top: .xml 30, .properties 5, .jar 2)

## Summary
- 3539 nodes · 11587 edges · 192 communities (87 shown, 105 thin omitted)
- Extraction: 96% EXTRACTED · 4% INFERRED · 0% AMBIGUOUS · INFERRED: 494 edges (avg confidence: 0.78)
- Token cost: 1,500 input · 500 output

## Community Hubs (Navigation)
- LyricsBottomSheet.kt, Type.kt
- ArtistNavigator, AmcServerInfo
- t(), formatDuration()
- AndroidAutoSourceLoader, Context
- AuraWidgetCompact.kt, AuraWidget...
- AuraNotificationManager, Context
- DownloadManager, OfflineCollection
- AuraMediaService, AuraSessionPlayer
- android.app.Activity, android.ap...
- Bundle, Composable
- AuraConnectManager.kt, AuraConne...
- AnyObject, CarPlay
- AuraCoreProfile, AuraSyncManager
- BedsideScreen.kt, Activity
- UserProfileService.kt, defaultFo...
- AmcMusicSearchItem, AmcSearchResult
- AuraAmpDesktopTest.kt, AuraAmpDe...
- ResolvedAudioStream, PreferredAu...
- WelcomeScreen.kt, auraBackground()
- DesktopAuraPlayGateway.kt, Deskt...
- ArtistModels.kt, AlbumInfo
- AuraPlayService.kt, AuraPlayDevice
- MediaServersService.kt, Result
- SonosLanBridgeTest.kt, Test
- DesktopAuraCoreRepository, AuraG...
- AuraPlayCastService.kt, AuraNoti...
- AuraCoreService.kt, AuraCoreConn...
- AuraAmpCompanionProvider.kt, Aur...
- AudioPlayerManager, Listener
- SpotifyImportService.kt, Result
- Context, JSONObject
- AndroidAutoSourceLoader.kt, Aura...
- AmcAlbumItem, AmcDownloadJob
- AndroidTvAudioEngine.kt, Android...
- AuraCoreTls.kt, Certificate
- LocalAuraPlaybackBridge, LocalAu...
- EqBandRow(), EqualizerPanel()
- AmcManager.kt, ArtistExtrasApi.kt
- DesktopLiveWallpaper.kt, Desktop...
- VlcAudioEngine.kt, Equalizer
- tr(), AuraConnectRemoteSheet()
- AuraCoreTlsTest.kt, AuraCoreTlsTest
- TopWidgetService.kt, defaultTopW...
- AudioEngine.kt, AudioEngine
- EqualizerModels.kt, builtInEqual...
- CatalogService.kt, ArtistShowcas...
- ArtistNavigator.kt, ArtistRef
- AuraEqualizerManager.kt, AuraEqu...
- AlternatingClockDisplay(), Bedsi...
- SourceHttp.kt, JSONObject
- AuraStreamProxy, Route
- AuraTvFocus.kt, auraTvFocusable()
- AuraPlayReceiver.kt, AuraPlayRec...
- AppleMusicSource, Context
- AppleMusicAuthActivity.kt, Apple...
- ImportSummary, Context
- LocalMetadataStore.kt, EditableT...
- DeezerHiFiProxy, DeezerRoute
- AndroidSonosBridge, Context
- AuraArtworkImage.desktop.kt, cre...
- AuraPlayCastService, Context
- CreatePlaylistDialog(), Composable
- AudioQuality, HIGH_320
- TrendingArtistItem, AuraScaffold()
- PhotoBackup.kt, PhotoBackupJob
- SourceImporter.kt, Context
- Context, Synchronized
- TvRemote.kt, Composable
- DesktopStorage.kt, DesktopStorage
- PlexManager, PlexPinResponse
- Context, MobileAuraGuard
- FollowManager.kt, FollowedArtist
- AuraCoreTls, Encrypted
- VlcSmoke.kt, main()
- AuraAmpI18n.kt, AuraAmpI18n
- AuraPlayMediaServer, Offer
- AuraAmpExtras.kt, AuraDailyQuote...
- MusicSource.kt, Context
- SpotifySource.kt, Context
- ProfileAvatarImage.android.kt, d...
- TrackItem, LocalAudioLoader
- fetchScreensaverWeather(), Scree...
- ListeningStatsManager.kt, Context
- I18n.kt, I18n
- DeezerMatcher, MatchReport
- RailSection, ABOUT
- EmbyConnectionResult, EmbyManager
- JellyfinConnectionResult, Jellyf...
- I18nTest.kt, I18nTest
- LyricsService.kt, LyricLine
- AccentChipButton(), CompactField()
- AuraListeningStats, AuraListenin...
- DesktopAuraGuardHello, main()
- AuraArtworkImage.kt, ConfigureAu...
- NotificationsScreen.kt, AlertAct...
- parseAlbums(), parseArtists()
- ContextKind, ALBUM
- Phase, AWAITING_APPROVAL
- RepeatMode, ALL
- AuraPlayPhase, AWAITING_APPROVAL
- MusicVideosScreen.kt, Composable
- build.gradle.kts, registerGuardG...
- ArtworkMotif, AMBER_HORIZON
- Composable, FocusRequester
- NetworkCallback, android
- AuraListeningStatsStorage, AuraL...
- AboutQualityBullet(), AboutScreen()
- Composable, OptIn
- MobileOnboardingStep, CHOOSE
- ComponentActivity, MainActivity
- OnboardingStep, CHOOSE
- Bridge, JavascriptInterface
- AuraArtworkImage.android.kt, cre...
- DiscoveryLayout, GRID
- AuraAmp Mobile Audio API Guide, ...
- AuraAmp CarPlay Readme, AuraAmp ...

## God Nodes (most connected - your core abstractions)
1. `Track` - 175 edges
2. `TrackItem` - 160 edges
3. `tr()` - 157 edges
4. `AuraAmpApp()` - 138 edges
5. `UserPreferences` - 86 edges
6. `AuraConnectManager` - 76 edges
7. `DesktopAuraPlayGateway` - 70 edges
8. `AudioPlayerManager` - 70 edges
9. `MainScreen()` - 61 edges
10. `t()` - 60 edges

## Surprising Connections (you probably didn't know these)
- `AuraAmp Mobile Audio API Guide` --documents--> `AuraAmp Android Readme`  [INFERRED]
  API.md → android/AURA_AMP_v1.3.0_Android/README.md
- `AuraAmp Desktop Readme` --references--> `AuraAmp Mobile Audio API Guide`  [INFERRED]
  AuraAmp Desktop/README.md → API.md
- `main()` --calls--> `DesktopLiveWallpaper()`  [INFERRED]
  AuraAmp Desktop/desktop/src/main/kotlin/no/aura/amp/desktop/Main.kt → AuraAmp Desktop/desktop/src/main/kotlin/no/aura/amp/desktop/DesktopLiveWallpaper.kt
- `main()` --calls--> `DesktopMediaKeys()`  [INFERRED]
  AuraAmp Desktop/desktop/src/main/kotlin/no/aura/amp/desktop/Main.kt → AuraAmp Desktop/desktop/src/main/kotlin/no/aura/amp/desktop/DesktopMediaKeys.kt
- `main()` --calls--> `VlcAudioEngine`  [INFERRED]
  AuraAmp Desktop/desktop/src/main/kotlin/no/aura/amp/desktop/Main.kt → AuraAmp Desktop/desktop/src/main/kotlin/no/aura/amp/desktop/VlcAudioEngine.kt

## Import Cycles
- None detected.

## Communities (192 total, 105 thin omitted)

### Community 0 - "LyricsBottomSheet.kt, Type.kt"
Cohesion: 0.07
Nodes (3): AuraColors, auraTrackContextTrigger(), FollowingScreen()

### Community 1 - "ArtistNavigator, AmcServerInfo"
Cohesion: 0.11
Nodes (5): ArtistNavigator, AmcServerInfo, ContextMenuNavigator, albumCollectionKey(), CategoryBox()

### Community 2 - "t(), formatDuration()"
Cohesion: 0.05
Nodes (49): t(), formatDuration(), AuraArtworkImage(), EqualizerBars(), AuraNavigationRail(), RailIconItem(), RailProfileItem(), ContextHeaderRow() (+41 more)

### Community 3 - "AndroidAutoSourceLoader, Context"
Cohesion: 0.09
Nodes (7): AndroidAutoSourceLoader, UserPreferences, DailyQuote, EmbyScreen(), HomeScreen(), JellyfinScreen(), EmbySettingsCard()

### Community 4 - "AuraWidgetCompact.kt, AuraWidget..."
Cohesion: 0.09
Nodes (7): AuraWidgetCompact, AuraWidgetEngine, WidgetSize, COMPACT, LARGE, MEDIUM, AuraWidgetLarge

### Community 5 - "AuraNotificationManager, Context"
Cohesion: 0.07
Nodes (15): AuraNotificationManager, PhotoBackup, Item, Status, AuraNotification, NotificationRowItem(), NotificationsSheet(), PhotoBackupCard() (+7 more)

### Community 6 - "DownloadManager, OfflineCollection"
Cohesion: 0.08
Nodes (10): DownloadManager, OfflineCollection, DownloadService, DownloadIndicator(), OfflineSwitchCard(), playlistCollectionKey(), rememberNotificationPermissionRequest(), copyPlaylistCover() (+2 more)

### Community 7 - "AuraMediaService, AuraSessionPlayer"
Cohesion: 0.07
Nodes (3): AuraMediaService, AuraSessionPlayer, Player.Listener

### Community 8 - "android.app.Activity, android.ap..."
Cohesion: 0.07
Nodes (5): AuraCastOptionsProvider, AuraCredentialVault, AuraUpdateAgent, BroadcastReceiver, AuraWidget

### Community 9 - "Bundle, Composable"
Cohesion: 0.08
Nodes (27): TvLiveWallpaper(), TvMusicVideoPlayerOverlay(), main(), renderSnapshot(), MusicVideoItem, ArtistReleaseAlert, CatalogSearchResults, CompanionShelf (+19 more)

### Community 10 - "AuraConnectManager.kt, AuraConne..."
Cohesion: 0.07
Nodes (6): AuraConnectManager, Device, IncomingRequest, PairedTv, QueueItem, RemoteState

### Community 11 - "AnyObject, CarPlay"
Cohesion: 0.06
Nodes (17): CarPlay, Foundation, AuraCarPlayIntegration, AuraCarPlayMusicLibrary, AuraCarPlayPlaylist, AuraCarPlaySceneDelegate, AuraCarPlayTrack, AuraAmpCompanionSnapshot (+9 more)

### Community 12 - "AuraCoreProfile, AuraSyncManager"
Cohesion: 0.11
Nodes (8): AuraCoreProfile, AuraSyncManager, DeviceLinkProfileInfo, AuraSyncStatus, ProfileSetupDialog(), tailnetAddresses(), ListeningStatCard(), ProfileScreen()

### Community 14 - "UserProfileService.kt, defaultFo..."
Cohesion: 0.10
Nodes (8): defaultFollowedArtists(), defaultProfiles(), FollowedArtist, InMemoryUserProfileStore, UserProfile, UserProfileStore, DesktopUserProfileStore, LoadedData

### Community 15 - "AmcMusicSearchItem, AmcSearchResult"
Cohesion: 0.11
Nodes (12): AmcMusicSearchItem, AmcSearchResult, DeezerApi, MusicRepository, Track, fallbackAlbumsList(), fallbackHeroList(), fallbackReleasesList() (+4 more)

### Community 16 - "AuraAmpDesktopTest.kt, AuraAmpDe..."
Cohesion: 0.10
Nodes (6): AuraAmpDesktopTest, defaultSamplePlaylists(), InMemoryPlaylistStore, PlaylistStore, UserPlaylist, DesktopPlaylistStore

### Community 17 - "ResolvedAudioStream, PreferredAu..."
Cohesion: 0.10
Nodes (9): ResolvedAudioStream, PreferredAudioQuality, AUTO, HIGH, LOSSLESS, NORMAL, paletteForKey(), DesktopCatalogGateway (+1 more)

### Community 18 - "WelcomeScreen.kt, auraBackground()"
Cohesion: 0.07
Nodes (8): auraBackground(), GreetingUtils, auraBackdrop(), AuraAmpIcon(), AuraAmpLogoBadge(), AuraArtworkCanvas(), AnimatedWeatherIcon(), currentClockDisplay()

### Community 20 - "ArtistModels.kt, AlbumInfo"
Cohesion: 0.13
Nodes (23): AlbumInfo, ArtistEvent, ArtistInfo, ArtistLinks, MusicVideo, RelatedArtist, Release, ArtistPage (+15 more)

### Community 21 - "AuraPlayService.kt, AuraPlayDevice"
Cohesion: 0.08
Nodes (6): AuraPlayDevice, AuraPlayGateway, AuraPlayQueueItem, AuraPlayRemoteState, NoOpAuraPlayGateway, PendingSasPrompt

### Community 22 - "MediaServersService.kt, Result"
Cohesion: 0.12
Nodes (9): MediaServerKind, EMBY, JELLYFIN, PLEX, MediaServersGateway, MediaServerStatus, NoOpMediaServersGateway, PlexPinState (+1 more)

### Community 23 - "SonosLanBridgeTest.kt, Test"
Cohesion: 0.10
Nodes (3): SonosLanBridgeTest, SonosLanBridge, SonosSpeaker

### Community 25 - "AuraPlayCastService.kt, AuraNoti..."
Cohesion: 0.09
Nodes (4): MainActivity, AuraAmpTvRuntime, AuraTvPlaybackService, DesktopLyricsFetcher

### Community 26 - "AuraCoreService.kt, AuraCoreConn..."
Cohesion: 0.09
Nodes (8): AuraCoreConnectionInfo, AuraCoreLibraryData, AuraCorePlaylist, AuraCoreRepository, AuraMusicEngineStatus, DiscoveredCoreServer, NoOpAuraCoreRepository, AuraSyncSnapshot

### Community 28 - "AuraAmpCompanionProvider.kt, Aur..."
Cohesion: 0.08
Nodes (4): AuraAmpCompanionProvider, Playback, AuraAmpCompanionProvider, Playback

### Community 29 - "AudioPlayerManager, Listener"
Cohesion: 0.09
Nodes (3): AudioPlayerManager, Listener, LocalSnapshot

### Community 30 - "SpotifyImportService.kt, Result"
Cohesion: 0.14
Nodes (7): NoOpSpotifyImportGateway, SpotifyAuthStatus, SpotifyImportGateway, SpotifyImportResult, SpotifyPlaylistSummary, DesktopSpotifyImportGateway, RawSpotifyTrack

### Community 31 - "Context, JSONObject"
Cohesion: 0.16
Nodes (4): PlaylistManager, UnsentPlaylistSync, Playlist, UserStats

### Community 33 - "AmcAlbumItem, AmcDownloadJob"
Cohesion: 0.15
Nodes (12): AmcAlbumItem, AmcDownloadJob, AmcLibrarySummary, AmcManager, AmcMusicStatus, AmcPairResult, AlbumCardItem(), AmcDownloadJobCard() (+4 more)

### Community 35 - "AuraCoreTls.kt, Certificate"
Cohesion: 0.10
Nodes (4): DesktopAuraCoreTlsTest, AuraCoreTls, Encrypted, X509TrustManager

### Community 37 - "EqBandRow(), EqualizerPanel()"
Cohesion: 0.09
Nodes (15): EqBandRow(), EqualizerPanel(), formatDb(), AuraProfileAvatarImage(), decodeBase64Photo(), loadBundledProfileAvatar(), ScreensaverSelectionMode, PHOTO_SLIDESHOW (+7 more)

### Community 39 - "DesktopLiveWallpaper.kt, Desktop..."
Cohesion: 0.08
Nodes (8): DesktopLiveWallpaper(), BufferFormatCallbackAdapter, RenderCallback, DesktopLiveWallpaperResourceAnchor, extractBundledWallpaper(), DesktopMediaKeys(), MacMediaCallback, MacMediaLibrary

### Community 41 - "tr(), AuraConnectRemoteSheet()"
Cohesion: 0.09
Nodes (14): tr(), AuraConnectRemoteSheet(), DeviceSwitcher(), RemotePanel(), SwitchRow(), AlbumDetailScreen(), DetailTopBar(), formatLength() (+6 more)

### Community 43 - "TopWidgetService.kt, defaultTopW..."
Cohesion: 0.12
Nodes (16): defaultTopWidgets(), InMemoryTopWidgetStore, TopWidgetStore, TopWidgetType, ACTIVE_SOURCE, AUDIO_OUTPUT, CHARTS, DISCOVER_MIX (+8 more)

### Community 44 - "AudioEngine.kt, AudioEngine"
Cohesion: 0.12
Nodes (3): AudioEngine, AudioFormatInfo, StaticAudioEngine

### Community 45 - "EqualizerModels.kt, builtInEqual..."
Cohesion: 0.14
Nodes (6): builtInEqualizerPresets(), EqualizerPreset, EqualizerState, EqualizerStore, InMemoryEqualizerStore, DesktopEqualizerStore

### Community 46 - "CatalogService.kt, ArtistShowcas..."
Cohesion: 0.10
Nodes (6): ArtistShowcaseData, BrowseGenre, CatalogGateway, defaultBrowseGenres(), EclipseStatus, NoOpCatalogGateway

### Community 47 - "ArtistNavigator.kt, ArtistRef"
Cohesion: 0.09
Nodes (23): ArtistRef, ArtistSection, DISCOGRAPHY, EVENTS, POPULAR, VIDEOS, Detail, Album (+15 more)

### Community 48 - "AuraEqualizerManager.kt, AuraEqu..."
Cohesion: 0.20
Nodes (6): AuraEqualizerManager, EqBand, EqPreset, EqState, EqPresetChip(), EqualizerSheet()

### Community 49 - "AlternatingClockDisplay(), Bedsi..."
Cohesion: 0.10
Nodes (13): AlternatingClockDisplay(), BedsideScreen(), findScreensaverVideos(), getFormattedTime(), getUpcomingAlarm(), CastMiniBar(), FloatingBottomNavBar(), FloatingMiniPlayerCard() (+5 more)

### Community 50 - "SourceHttp.kt, JSONObject"
Cohesion: 0.21
Nodes (4): SourceHttp, Response, YouTubeMusicSource, Auth

### Community 51 - "AuraStreamProxy, Route"
Cohesion: 0.14
Nodes (5): AuraStreamProxy, Route, AuthenticatedHttp, DeezerStriped, Guarded

### Community 52 - "AuraTvFocus.kt, auraTvFocusable()"
Cohesion: 0.12
Nodes (7): auraTvFocusable(), AboutBulletCard(), AboutCard(), AboutMetaChip(), AboutScreen(), HelpRow(), ShortcutRow()

### Community 54 - "AuraPlayReceiver.kt, AuraPlayRec..."
Cohesion: 0.11
Nodes (5): AuraPlayReceiver, RepeatMode, ALL, OFF, ONE

### Community 55 - "AppleMusicSource, Context"
Cohesion: 0.19
Nodes (4): AppleMusicSource, SourceResult, Err, Ok

### Community 56 - "AppleMusicAuthActivity.kt, Apple..."
Cohesion: 0.14
Nodes (3): AppleMusicAuthActivity, WebChromeClient, WebChromeClient

### Community 58 - "ImportSummary, Context"
Cohesion: 0.23
Nodes (3): ImportSummary, LocalAudioManager, Tags

### Community 59 - "LocalMetadataStore.kt, EditableT..."
Cohesion: 0.18
Nodes (5): EditableTrackMetadata, LocalMetadataStore, AudioFileMetadata, AudioMetadataReader, LocalMetadataStore

### Community 60 - "DeezerHiFiProxy, DeezerRoute"
Cohesion: 0.17
Nodes (3): DeezerHiFiProxy, DeezerRoute, GuardedRoute

### Community 62 - "AuraArtworkImage.desktop.kt, cre..."
Cohesion: 0.13
Nodes (3): createAuraImageHttpClient(), AuraPlayMediaServer, Share

### Community 64 - "CreatePlaylistDialog(), Composable"
Cohesion: 0.13
Nodes (12): CreatePlaylistDialog(), EditorField(), fieldColors(), LocalTrackEditorDialog(), ContextMenuItem(), deleteLocalTrack(), TrackContextMenuSheet(), FollowedArtistCircle() (+4 more)

### Community 66 - "AudioQuality, HIGH_320"
Cohesion: 0.16
Nodes (6): AudioQuality, HIGH_320, LOSSLESS_FLAC, STANDARD_128, EclipseManager, DeezerSession

### Community 67 - "TrendingArtistItem, AuraScaffold()"
Cohesion: 0.12
Nodes (14): TrendingArtistItem, AuraScaffold(), OutputDevicePopover(), QuickPlaylistPopover(), ScreensaverWallpaper, BISON_WILD_WEST, CITYSCAPE, HYDRANGEAS_RAIN (+6 more)

### Community 69 - "SourceImporter.kt, Context"
Cohesion: 0.19
Nodes (10): SourceImporter, Outcome, Done, Failed, brandColor(), describe(), ImportRow(), LinkImportRow() (+2 more)

### Community 71 - "TvRemote.kt, Composable"
Cohesion: 0.13
Nodes (3): remoteTvs(), RemoteTvTarget, TvRemoteButton()

### Community 75 - "PlexManager, PlexPinResponse"
Cohesion: 0.18
Nodes (10): PlexManager, PlexPinResponse, PlexUser, MobileOnboardingOverlay(), OnboardingCardButton(), AppearanceCard(), JellyfinSettingsCard(), LanguagePickerCard() (+2 more)

### Community 77 - "FollowManager.kt, FollowedArtist"
Cohesion: 0.31
Nodes (4): FollowedArtist, FollowManager, FollowedArtistGridCell(), FollowedArtistsScreen()

### Community 78 - "AuraCoreTls, Encrypted"
Cohesion: 0.24
Nodes (3): AuraCoreTls, Encrypted, PinnedOrigin

### Community 79 - "VlcSmoke.kt, main()"
Cohesion: 0.12
Nodes (9): main(), writeTestWav(), PlaybackStatus, BUFFERING, ENDED, ERROR, IDLE, PAUSED (+1 more)

### Community 80 - "AuraAmpI18n.kt, AuraAmpI18n"
Cohesion: 0.21
Nodes (5): AuraAmpI18n, AuraAmpOnboardingOverlay(), OnboardingChoiceCard(), OnboardingPill(), OnboardingTextField()

### Community 82 - "AuraAmpExtras.kt, AuraDailyQuote..."
Cohesion: 0.17
Nodes (12): AuraDailyQuoteClient, AuraLyricsClient, AuraLyricsLookup, Failed, Found, RateLimited, AuraQuote, linesFor() (+4 more)

### Community 83 - "MusicSource.kt, Context"
Cohesion: 0.22
Nodes (3): MusicSource, MusicSources, SourcePlaylist

### Community 85 - "ProfileAvatarImage.android.kt, d..."
Cohesion: 0.19
Nodes (6): decodeBase64Photo(), loadBundledProfileAvatar(), object@L15, decodeBase64Photo(), loadBundledProfileAvatar(), object@L15

### Community 87 - "fetchScreensaverWeather(), Scree..."
Cohesion: 0.15
Nodes (14): fetchScreensaverWeather(), ScreensaverWeather, ScreensaverWeatherKind, CLEAR, CLOUDY, DRIZZLE, screensaverWeatherKind(), FOG (+6 more)

### Community 88 - "ListeningStatsManager.kt, Context"
Cohesion: 0.42
Nodes (3): ListeningStatsManager, ListeningStatsSnapshot, RawListeningStatsState

### Community 89 - "I18n.kt, I18n"
Cohesion: 0.18
Nodes (4): I18n, r(), twoTone(), same()

### Community 90 - "DeezerMatcher, MatchReport"
Cohesion: 0.36
Nodes (3): DeezerMatcher, MatchReport, SourceTrack

### Community 91 - "RailSection, ABOUT"
Cohesion: 0.15
Nodes (13): RailSection, ABOUT, AUDIO, BROWSE, FOLLOWING, HOME, LIBRARY, LYRICS (+5 more)

### Community 92 - "EmbyConnectionResult, EmbyManager"
Cohesion: 0.32
Nodes (3): EmbyConnectionResult, EmbyManager, EmbyUser

### Community 93 - "JellyfinConnectionResult, Jellyf..."
Cohesion: 0.32
Nodes (3): JellyfinConnectionResult, JellyfinManager, JellyfinUser

### Community 95 - "LyricsService.kt, LyricLine"
Cohesion: 0.31
Nodes (7): LyricLine, LyricsResult, Found, Loading, Unavailable, NoOpLyricsFetcher, parseSyncedLrc()

### Community 96 - "AccentChipButton(), CompactField()"
Cohesion: 0.33
Nodes (5): AccentChipButton(), CompactField(), OutputDeviceCard(), SecondaryActionChip(), ServerDeviceScreen()

### Community 97 - "AuraListeningStats, AuraListenin..."
Cohesion: 0.31
Nodes (3): AuraListeningStats, AuraListeningStatsSnapshot, AuraListeningStatsStorage

### Community 98 - "DesktopAuraGuardHello, main()"
Cohesion: 0.27
Nodes (3): DesktopAuraGuardHello, main(), AuraBoxNowPlayingPublisher

### Community 100 - "NotificationsScreen.kt, AlertAct..."
Cohesion: 0.33
Nodes (3): AlertActionButton(), NotificationsScreen(), toAlbumItem()

### Community 101 - "parseAlbums(), parseArtists()"
Cohesion: 0.31
Nodes (9): parseAlbums(), parseArtists(), parsePlaylists(), SearchItem, AlbumItem, AmcDownloadableItem, ArtistItem, PlaylistItem (+1 more)

### Community 102 - "ContextKind, ALBUM"
Cohesion: 0.22
Nodes (9): ContextKind, ALBUM, ARTIST, CHARTS, HOME, PLAYLIST, QUEUE, SERVER (+1 more)

### Community 103 - "Phase, AWAITING_APPROVAL"
Cohesion: 0.25
Nodes (8): Phase, AWAITING_APPROVAL, CONFIRM_SAS, CONNECTED, CONNECTING, FAILED, IDLE, SCANNING

### Community 104 - "RepeatMode, ALL"
Cohesion: 0.36
Nodes (4): RepeatMode, ALL, OFF, ONE

### Community 105 - "AuraPlayPhase, AWAITING_APPROVAL"
Cohesion: 0.25
Nodes (8): AuraPlayPhase, AWAITING_APPROVAL, CONFIRM_SAS, CONNECTED, CONNECTING, FAILED, IDLE, SCANNING

### Community 109 - "ArtworkMotif, AMBER_HORIZON"
Cohesion: 0.29
Nodes (7): ArtworkMotif, AMBER_HORIZON, CRIMSON_STAGE, MIDNIGHT_WAVE, MONOCHROME_VINYL, NEON_SUN, PORTRAIT

### Community 110 - "Composable, FocusRequester"
Cohesion: 0.43
Nodes (3): PlaylistField(), PlaylistSidebarItem(), PlaylistsScreen()

### Community 113 - "AboutQualityBullet(), AboutScreen()"
Cohesion: 0.53
Nodes (4): AboutQualityBullet(), AboutScreen(), AppOverviewCard(), LosslessFlacExplanationCard()

### Community 115 - "MobileOnboardingStep, CHOOSE"
Cohesion: 0.40
Nodes (5): MobileOnboardingStep, CHOOSE, FRESH, RESTORE_CORE, TRANSFER

### Community 117 - "OnboardingStep, CHOOSE"
Cohesion: 0.40
Nodes (5): OnboardingStep, CHOOSE, RESTORE_CORE, START_FRESH, TRANSFER_DEVICE

### Community 122 - "DiscoveryLayout, GRID"
Cohesion: 0.67
Nodes (3): DiscoveryLayout, GRID, LIST

### Community 123 - "AuraAmp Mobile Audio API Guide, ..."
Cohesion: 0.67
Nodes (3): AuraAmp Mobile Audio API Guide, AuraAmp Android Readme, AuraAmp Desktop Readme

## Knowledge Gaps
- **132 isolated node(s):** `IDLE`, `BUFFERING`, `PLAYING`, `PAUSED`, `ENDED` (+127 more)
  These have ≤1 connection - possible missing edges. (Counts symbols only; 559 node(s) total have ≤1 connection when file, concept and rationale nodes are included.)
- **105 thin communities (<3 nodes) omitted from report** — run `graphify query` to explore isolated nodes.

## Suggested Questions
_Questions this graph is uniquely positioned to answer:_

- **Why does `TrackItem` connect `TrackItem, LocalAudioLoader` to `LyricsBottomSheet.kt, Type.kt`, `t(), formatDuration()`, `Bundle, Composable`, `AuraAmpDesktopTest.kt, AuraAmpDe...`, `ResolvedAudioStream, PreferredAu...`, `WelcomeScreen.kt, auraBackground()`, `DesktopAuraPlayGateway.kt, Deskt...`, `AuraPlayService.kt, AuraPlayDevice`, `MediaServersService.kt, Result`, `SonosLanBridgeTest.kt, Test`, `DesktopAuraCoreRepository, AuraG...`, `AuraCoreService.kt, AuraCoreConn...`, `SpotifyImportService.kt, Result`, `AndroidAutoSourceLoader.kt, Aura...`, `AndroidTvAudioEngine.kt, Android...`, `LocalAuraPlaybackBridge, LocalAu...`, `AmcManager.kt, ArtistExtrasApi.kt`, `VlcAudioEngine.kt, Equalizer`, `AudioEngine.kt, AudioEngine`, `CatalogService.kt, ArtistShowcas...`, `PlayCommand`, `DownloadManager.kt, LocalAudioMa...`, `TrendingArtistItem, AuraScaffold()`, `PhotoBackup.kt, PhotoBackupJob`, `AuraSnapshot, Result`, `VlcSmoke.kt, main()`, `Composable, FocusRequester`?**
  _High betweenness centrality (0.102) - this node is a cross-community bridge._
- **Are the 2 inferred relationships involving `AuraAmpApp()` (e.g. with `.remember()` and `AuraScaffold()`) actually correct?**
  _`AuraAmpApp()` has 2 INFERRED edges - model-reasoned connections that need verification._
- **What connects `IDLE`, `BUFFERING`, `PLAYING` to the rest of the system?**
  _132 weakly-connected nodes found - possible missing edges._
- **Should `LyricsBottomSheet.kt, Type.kt` be split into smaller, more focused modules?**
  _Cohesion score 0.0653968253968254 - nodes in this community are weakly interconnected._
- **Why does `Track` connect `AmcMusicSearchItem, AmcSearchResult` to `ArtistNavigator, AmcServerInfo`, `t(), formatDuration()`, `AndroidAutoSourceLoader, Context`, `AuraWidgetCompact.kt, AuraWidget...`, `AuraNotificationManager, Context`, `DownloadManager, OfflineCollection`, `AuraMediaService, AuraSessionPlayer`, `AuraConnectManager.kt, AuraConne...`, `AuraCoreProfile, AuraSyncManager`, `BedsideScreen.kt, Activity`, `ArtistModels.kt, AlbumInfo`, `AuraMediaService.java, AuraWidge...`, `AudioPlayerManager, Listener`, `Context, JSONObject`, `AndroidAutoSourceLoader.kt, Aura...`, `AmcAlbumItem, AmcDownloadJob`, `AmcManager.kt, ArtistExtrasApi.kt`, `tr(), AuraConnectRemoteSheet()`, `ArtistNavigator.kt, ArtistRef`, `AlternatingClockDisplay(), Bedsi...`, `AuraPlayReceiver.kt, AuraPlayRec...`, `ImportSummary, Context`, `CreatePlaylistDialog(), Composable`, `DownloadManager.kt, LocalAudioMa...`, `AudioQuality, HIGH_320`, `PlexManager, PlexPinResponse`, `DeezerMatcher, MatchReport`, `EmbyConnectionResult, EmbyManager`, `JellyfinConnectionResult, Jellyf...`, `parseAlbums(), parseArtists()`?**
  _High betweenness centrality (0.090) - this node is a cross-community bridge._
- **Should `ArtistNavigator, AmcServerInfo` be split into smaller, more focused modules?**
  _Cohesion score 0.10716952949962659 - nodes in this community are weakly interconnected._
- **Why does `AuraAmpApp()` connect `Bundle, Composable` to `t(), formatDuration()`, `BedsideScreen.kt, Activity`, `UserProfileService.kt, defaultFo...`, `AuraAmpDesktopTest.kt, AuraAmpDe...`, `ResolvedAudioStream, PreferredAu...`, `DesktopAuraPlayGateway.kt, Deskt...`, `AuraPlayService.kt, AuraPlayDevice`, `MediaServersService.kt, Result`, `SonosLanBridgeTest.kt, Test`, `DesktopAuraCoreRepository, AuraG...`, `AuraCoreService.kt, AuraCoreConn...`, `SpotifyImportService.kt, Result`, `LocalAuraPlaybackBridge, LocalAu...`, `TopWidgetService.kt, defaultTopW...`, `AudioEngine.kt, AudioEngine`, `EqualizerModels.kt, builtInEqual...`, `CatalogService.kt, ArtistShowcas...`, `PlayCommand`, `TrendingArtistItem, AuraScaffold()`, `DesktopStorage.kt, DesktopStorage`, `AuraSnapshot, Result`, `AuraAmpI18n.kt, AuraAmpI18n`, `TrackItem, LocalAudioLoader`, `LyricsService.kt, LyricLine`, `DesktopAuraGuardHello, main()`, `AuraArtworkImage.kt, ConfigureAu...`?**
  _High betweenness centrality (0.085) - this node is a cross-community bridge._