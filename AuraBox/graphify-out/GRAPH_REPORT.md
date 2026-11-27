# Graph Report - AuraBox  (2026-11-27)

## Corpus Check
- cluster-only mode — file stats not available

## Summary
- 3621 nodes · 9066 edges · 212 communities (112 shown, 100 thin omitted)
- Extraction: 92% EXTRACTED · 8% INFERRED · 0% AMBIGUOUS · INFERRED: 717 edges (avg confidence: 0.82)
- Token cost: 0 input · 0 output

## Graph Freshness
- Built from commit: `dc056d62`
- Run `git rev-parse HEAD` and compare to check if the graph is stale.
- Run `graphify update .` after code changes (no API cost).

## Community Hubs (Navigation)
- Community 0
- Community 1
- Community 2
- Community 3
- Community 4
- Community 5
- Community 6
- Community 7
- Community 8
- Community 9
- Community 10
- Community 11
- Community 12
- Community 13
- Community 14
- Community 15
- Community 16
- Community 17
- Community 18
- Community 19
- Community 20
- Community 21
- Community 22
- Community 23
- Community 24
- Community 25
- Community 26
- Community 27
- Community 28
- Community 29
- Community 30
- Community 31
- Community 32
- Community 33
- Community 34
- Community 35
- Community 36
- Community 37
- Community 38
- Community 39
- Community 40
- Community 41
- Community 42
- Community 43
- Community 44
- Community 45
- Community 46
- Community 47
- Community 48
- Community 49
- Community 50
- Community 51
- Community 52
- Community 53
- Community 54
- Community 55
- Community 56
- Community 57
- Community 58
- Community 59
- Community 60
- Community 61
- Community 62
- Community 63
- Community 64
- Community 65
- Community 66
- Community 67
- Community 68
- Community 69
- Community 70
- Community 71
- Community 72
- Community 73
- Community 74
- Community 75
- Community 76
- Community 77
- Community 78
- Community 79
- Community 80
- Community 82
- Community 83
- Community 84
- Community 85
- Community 86
- Community 87
- Community 88
- Community 89
- Community 90
- Community 91
- Community 92
- Community 93
- Community 94
- Community 95
- Community 96
- Community 97
- Community 98
- Community 99
- Community 100
- Community 101
- Community 102
- Community 103
- Community 104
- Community 105
- Community 106
- Community 107
- Community 108
- Community 109
- Community 110
- Community 111
- Community 112
- Community 113
- Community 114
- Community 115
- Community 116
- Community 117
- Community 118
- Community 119
- Community 120
- Community 121
- Community 122
- Community 123
- Community 124
- Community 125
- Community 126
- Community 127
- Community 128
- Community 129
- Community 130
- Community 131
- Community 133
- Community 134
- Community 135
- Community 136
- Community 137
- Community 138
- Community 139
- Community 140
- Community 141
- Community 142
- Community 144
- Community 145
- Community 146
- Community 147
- Community 148
- Community 149
- Community 150
- Community 151
- Community 152
- Community 153
- Community 154
- Community 157
- Community 158
- Community 159
- Community 160
- Community 161
- Community 162
- Community 163
- Community 164
- Community 165

## God Nodes (most connected - your core abstractions)
1. `JSONObject` - 129 edges
2. `t()` - 113 edges
3. `AuraGuard` - 104 edges
4. `AuraConnect` - 80 edges
5. `JSONArray` - 55 edges
6. `JvmExtensions` - 55 edges
7. `AuraLauncher()` - 54 edges
8. `AuraCoreClient` - 35 edges
9. `Pill()` - 34 edges
10. `clock()` - 33 edges

## Surprising Connections (you probably didn't know these)
- `main()` --calls--> `AuraBoxApp()`  [INFERRED]
  desktop/src/main/kotlin/no/aura/box/desktop/Main.kt → shared/src/commonMain/kotlin/no/aura/box/App.kt
- `DesktopEnv` --calls--> `VaultUltraCodeStore`  [INFERRED]
  desktop/src/main/kotlin/no/aura/box/desktop/DesktopEnv.kt → shared/src/commonMain/kotlin/no/aura/box/jvm/JvmEnv.kt
- `DesktopEnv` --calls--> `VaultMediaAccountStore`  [INFERRED]
  desktop/src/main/kotlin/no/aura/box/desktop/DesktopEnv.kt → shared/src/commonMain/kotlin/no/aura/box/jvm/MediaServers.kt
- `tomatoRating()` --calls--> `JSONObject`  [INFERRED]
  tv/src/main/java/no/aura/launcher/CriticRatings.kt → shared/src/commonMain/kotlin/no/aura/compat/Json.kt
- `parseGeocode()` --calls--> `JSONObject`  [INFERRED]
  tv/src/main/java/no/aura/launcher/Weather.kt → shared/src/commonMain/kotlin/no/aura/compat/Json.kt

## Import Cycles
- None detected.

## Communities (212 total, 100 thin omitted)

### Community 0 - "Community 0"
Cohesion: 0.05
Nodes (12): TrackMenu(), genreFontWeight(), back(), totalText(), runtimeLabel(), GenreLettering, genreLettering(), nextHeroIndex() (+4 more)

### Community 1 - "Community 1"
Cohesion: 0.04
Nodes (17): coreMediaId(), newPlayer(), selectedIndex(), selectTrack(), VideoOptionMenu(), VideoPlayerControls(), AmpAmbientSettings, refreshUploads() (+9 more)

### Community 2 - "Community 2"
Cohesion: 0.06
Nodes (26): ampJson(), AmpPlayer, ampServerTrack(), AmpTrack, discoverMusic(), discoverReleases(), musicLibraries(), musicTracks() (+18 more)

### Community 3 - "Community 3"
Cohesion: 0.09
Nodes (22): AuraGuard, GuardCrypto, GuardPolicy, OutgoingPairing, PairingOffer, PairKeys, PeerInfo, PendingApproval (+14 more)

### Community 4 - "Community 4"
Cohesion: 0.04
Nodes (31): Approval, Approve, Deny, Registration, AuraConnectContract, AuraCortex, AuraCredentialGrantWindow, AuraOSEngine (+23 more)

### Community 5 - "Community 5"
Cohesion: 0.06
Nodes (12): SpotifyImport, SpotifyPlaylist, HttpExchange, AuraConnectCommandException, AuraPlaybackCommandHandler, AuraPlaybackTarget, AuraPlaylistPushHandler, AuraPlaylistReference (+4 more)

### Community 6 - "Community 6"
Cohesion: 0.06
Nodes (22): Availability, Catalog, Sections, titles(), WatchProvider, EditorialCardDimensions, editorialCardDimensions(), heroAfterFocusDelay() (+14 more)

### Community 7 - "Community 7"
Cohesion: 0.08
Nodes (40): albumOf(), ampJson(), AmpTrack, artistOf(), chartPlaylists(), DeezerAlbum, deezerAlbumTracks(), DeezerArtist (+32 more)

### Community 8 - "Community 8"
Cohesion: 0.08
Nodes (27): broadcasterApp(), featuredFootballMatches(), FootballCard(), FootballFavourite, FootballFavouriteSearch(), FootballMatch, FootballPreferences(), FootballProviderRow() (+19 more)

### Community 9 - "Community 9"
Cohesion: 0.09
Nodes (12): AuraConnect, DeviceType, AMP, DESKTOP, PHONE, TABLET, TV, DiscoveredDevice (+4 more)

### Community 10 - "Community 10"
Cohesion: 0.09
Nodes (25): EditorialLandscapeShelf(), EditorialPosterShelf(), GenreEntryShelf(), AuraLauncher(), ContentRow(), FilterButton(), HeaderControl(), NavigationRail() (+17 more)

### Community 11 - "Community 11"
Cohesion: 0.06
Nodes (24): main(), AuraBoxApp(), compactBar(), Destination, Apps, ComingSoon, Home, Likes (+16 more)

### Community 12 - "Community 12"
Cohesion: 0.08
Nodes (8): ConnectTransport, DeviceIdentity, NoOpTransport, Config, closeQuietly(), daemonThreads(), startsWith(), TcpTransport

### Community 13 - "Community 13"
Cohesion: 0.07
Nodes (7): AndroidKeystoreStorage, VaultUltraCodeStore, VaultMediaAccountStore, AndroidKeystoreStorage, InMemoryStorage, SecureStorage, FileSecureStorage

### Community 14 - "Community 14"
Cohesion: 0.06
Nodes (4): NativePlayer, NativePlayerListener, NativeTrack, FakePlayer

### Community 15 - "Community 15"
Cohesion: 0.07
Nodes (6): ExternalAudio, openExternally(), VlcAudio, VlcAudio, Media3Audio, AudioBackend

### Community 16 - "Community 16"
Cohesion: 0.13
Nodes (26): Shell(), titles(), HomeHeroCarousel(), homeHeroItems(), mostViewed(), AppsPage(), ComingSoonPage(), FavouriteSearch() (+18 more)

### Community 17 - "Community 17"
Cohesion: 0.07
Nodes (3): AuraHomeService, ProfileControls(), Profiles

### Community 18 - "Community 18"
Cohesion: 0.10
Nodes (16): AmcConnection, AmcDownload, amcEventKind(), AmcMusicSearch, AmcMusicStatus, AmcRelease, AmcServer, AmcSong (+8 more)

### Community 19 - "Community 19"
Cohesion: 0.12
Nodes (18): AmcAlbum, AmcArtist, AmcConnection, AmcDownload, amcEventKind(), AmcMusicSearch, AmcMusicStatus, AmcRelease (+10 more)

### Community 20 - "Community 20"
Cohesion: 0.10
Nodes (7): readPlaylists(), booleanOf(), JSONArray, JSONException, numberOf(), stringOf(), SimklSnapshot

### Community 21 - "Community 21"
Cohesion: 0.09
Nodes (13): CachingTmdbRepository, Feed, AIRING_TV, NOW_PLAYING, POPULAR_MOVIE, POPULAR_TV, TOP_MOVIE, TOP_TV (+5 more)

### Community 22 - "Community 22"
Cohesion: 0.09
Nodes (12): message(), featuredFootballMatches(), FootballFavourite, FootballMatch, FootballSearchResult, FootballStation, logo(), long() (+4 more)

### Community 23 - "Community 23"
Cohesion: 0.17
Nodes (7): ServerLibraryPlayback, ServerPlayback, ServerPlaybackEvent, PROGRESS, START, STOP, ServerPlaybackPolicy

### Community 24 - "Community 24"
Cohesion: 0.07
Nodes (4): MediaServers, ServerMatch, StreamProxy, ClientIdentity

### Community 25 - "Community 25"
Cohesion: 0.07
Nodes (13): main(), IpadVideoView(), NativePlayerListener, PlaybackQuality, FULL_HD, HD, HIGHEST, SD (+5 more)

### Community 26 - "Community 26"
Cohesion: 0.10
Nodes (12): Feed, AIRING_TV, NOW_PLAYING, POPULAR_MOVIE, POPULAR_TV, TOP_MOVIE, TOP_TV, TRENDING_ALL (+4 more)

### Community 27 - "Community 27"
Cohesion: 0.10
Nodes (22): isLiveApp(), LocalWeather, parseGeocode(), parseOpenMeteo(), readNBytesCompat(), roundCoordinate(), timeZoneCity(), TodayWeather (+14 more)

### Community 28 - "Community 28"
Cohesion: 0.13
Nodes (18): ResumeItem, AmcConnectionSettings(), AuraConnectSettings(), DeezerArlSettings(), SecretConnectionField(), HomeSettings(), Pill(), PlaybackSettings (+10 more)

### Community 29 - "Community 29"
Cohesion: 0.11
Nodes (4): androidTvMusicRuntime(), JvmExtensions, WatchRequest, AuraExtensions

### Community 30 - "Community 30"
Cohesion: 0.07
Nodes (25): ArtSizes, Certification, MediaType, MOVIE, TV, TitleRef, TmdbAiredEpisode, TmdbDetails (+17 more)

### Community 31 - "Community 31"
Cohesion: 0.08
Nodes (26): EntryType, ALBUM, ARTIST, EPISODE, MOVIE, OTHER, SERIES, TRACK (+18 more)

### Community 32 - "Community 32"
Cohesion: 0.16
Nodes (7): ServerLibraryPlayback, ServerPlayback, ServerPlaybackEvent, PROGRESS, START, STOP, ServerPlaybackPolicy

### Community 34 - "Community 34"
Cohesion: 0.11
Nodes (6): Simkl, JSONObject, nextSportmonksPage(), parseFootballFavourite(), parseSportmonksMatch(), FootballParsingTest

### Community 35 - "Community 35"
Cohesion: 0.11
Nodes (25): ConnectCodec, ConnectMessage, Ack, ArlRequest, ArlResponse, Call, CallResult, Denied (+17 more)

### Community 36 - "Community 36"
Cohesion: 0.12
Nodes (6): KeystorePlexDeviceKeys, PlexDeviceSigningKey, PlexDeviceJwt, PlexDeviceJwtClient, PlexDeviceSigningKey, PlexModernClient

### Community 37 - "Community 37"
Cohesion: 0.14
Nodes (18): PlatformBackHandler(), ArrowButton(), ContentRow(), FilterButton(), HomeCategories(), HomePosters(), Metrics, metricsFor() (+10 more)

### Community 38 - "Community 38"
Cohesion: 0.11
Nodes (11): DesktopEnv, LoopbackSpotifyRedirect, IosEnv, KeychainStorage, WebAuthSpotifyRedirect, NativeBridge, StartupTest, FakeBridge (+3 more)

### Community 39 - "Community 39"
Cohesion: 0.15
Nodes (3): clock(), AccountCodec, MediaServerService

### Community 42 - "Community 42"
Cohesion: 0.09
Nodes (7): Availability, WatchProvider, PlaybackSettings, Library, episodeWatchKey(), Seasons(), TitleDetails()

### Community 43 - "Community 43"
Cohesion: 0.20
Nodes (3): JellyfinEmbyClient, QuickConnect, ServerInfo

### Community 44 - "Community 44"
Cohesion: 0.20
Nodes (3): JellyfinEmbyClient, QuickConnect, ServerInfo

### Community 45 - "Community 45"
Cohesion: 0.18
Nodes (14): MorePage(), t(), Field(), color(), EntryRow(), PasswordConnect(), PlexConnect(), ServerSettings() (+6 more)

### Community 47 - "Community 47"
Cohesion: 0.09
Nodes (3): ScreensaverResources, SimklTokens, VaultSimklTokens

### Community 48 - "Community 48"
Cohesion: 0.13
Nodes (3): Bucket, SecurityEvent, CommandContext

### Community 50 - "Community 50"
Cohesion: 0.11
Nodes (13): EditFavoriteApps(), FavoriteAppsRow(), moveFavoriteApp(), AllAppsPage(), AppBannerCard(), AppCardColors, appCardColors(), launchTvApp() (+5 more)

### Community 51 - "Community 51"
Cohesion: 0.16
Nodes (4): PlexDeviceJwt, PlexDeviceJwtClient, PlexDeviceSigningKey, PlexModernClient

### Community 52 - "Community 52"
Cohesion: 0.09
Nodes (3): MainActivity, AndroidEnv, AndroidSpotifyRedirect

### Community 54 - "Community 54"
Cohesion: 0.12
Nodes (18): LocalWeather, parseOpenMeteo(), roundCoordinate(), timeZoneCity(), TodayWeather, weatherIcon(), WeatherKind, weatherKind() (+10 more)

### Community 55 - "Community 55"
Cohesion: 0.10
Nodes (14): ArtSizes, Certification, MediaType, MOVIE, TV, TitleRef, TmdbConfig, TmdbDetails (+6 more)

### Community 56 - "Community 56"
Cohesion: 0.15
Nodes (3): TmdbAiredEpisodeTest, NetworkSmokeTest, StreamProxyTest

### Community 57 - "Community 57"
Cohesion: 0.17
Nodes (8): HttpReply, SimklPin, SimklPinStatus, Approved, Failed, Pending, SlowDown, SimklV2Client

### Community 58 - "Community 58"
Cohesion: 0.17
Nodes (9): HttpReply, SimklPin, SimklPinStatus, Approved, Failed, Pending, SlowDown, SimklSnapshot (+1 more)

### Community 59 - "Community 59"
Cohesion: 0.19
Nodes (3): AuraCoreClient, CoreJson, AuraCoreSettings()

### Community 60 - "Community 60"
Cohesion: 0.18
Nodes (6): TabletStore, DesktopStore, IpadPlatform, IpadStore, KeyValueStore, TvMusicPlatform

### Community 61 - "Community 61"
Cohesion: 0.10
Nodes (17): Destination, ComingSoon, Home, Likes, List, Live, MediaServer, Movies (+9 more)

### Community 62 - "Community 62"
Cohesion: 0.13
Nodes (10): ContinueShelf(), readSystemHistory(), resumeIdentity(), ResumeItem, resumeKey(), resumeTitle(), selectMediaContinue(), systemResumeIntent() (+2 more)

### Community 63 - "Community 63"
Cohesion: 0.24
Nodes (11): tomatoRating(), DetailAction(), DetailHeading(), DetailPlay(), DetailTag(), EpisodeTile(), installedProviders(), InstalledWatchProvider (+3 more)

### Community 64 - "Community 64"
Cohesion: 0.13
Nodes (4): JvmPrefs, JvmPrefs, JvmPrefs, JvmPrefs

### Community 65 - "Community 65"
Cohesion: 0.18
Nodes (3): KeystoreMediaAccountStore, KeystorePlexDeviceKeys, PlexDeviceSigningKey

### Community 66 - "Community 66"
Cohesion: 0.14
Nodes (5): Catalog, Sections, today(), TmdbConfig, CachingTmdbRepository

### Community 67 - "Community 67"
Cohesion: 0.25
Nodes (3): JSONTokener, JsonWrite, wrap()

### Community 68 - "Community 68"
Cohesion: 0.21
Nodes (4): Json, Bad, Reader, obj()

### Community 69 - "Community 69"
Cohesion: 0.21
Nodes (4): Json, Bad, Reader, obj()

### Community 71 - "Community 71"
Cohesion: 0.17
Nodes (4): Net, HttpResponse, KtorTmdbHttp, TmdbHttp

### Community 72 - "Community 72"
Cohesion: 0.17
Nodes (3): main(), BufferFormatCallback, Listener

### Community 76 - "Community 76"
Cohesion: 0.21
Nodes (5): ModuleFlags, ModuleSettings, safeDestination(), visibleDestinations(), ModuleSettingsTest

### Community 77 - "Community 77"
Cohesion: 0.12
Nodes (16): Language, DA, DE, EN, ES, FR, JA, KO (+8 more)

### Community 78 - "Community 78"
Cohesion: 0.12
Nodes (17): EventType, BLOCKED_ADDRESS, DEVICE_PAIRED, DEVICE_UNPAIRED, KEY_MISMATCH, MALFORMED_MESSAGE, NON_LOCAL_ADDRESS, NOT_ALLOWED (+9 more)

### Community 79 - "Community 79"
Cohesion: 0.12
Nodes (16): error(), MediaError, AUTH_FAILED, BAD_RESPONSE, EXPIRED, FORBIDDEN, IDENTITY_MISMATCH, INSECURE_ADDRESS (+8 more)

### Community 80 - "Community 80"
Cohesion: 0.21
Nodes (3): KeystoreUltraCodeStore, MemoryUltraCodeStore, UltraCodeStore

### Community 82 - "Community 82"
Cohesion: 0.16
Nodes (4): CoreEventStream, AuraCoreLinkTest, CoreEventStream, MediaHttp

### Community 84 - "Community 84"
Cohesion: 0.15
Nodes (7): AuraMusicEngine, RemoteActionType, CLEAR_QUEUE, NEXT, PAUSE, PLAY, PREV

### Community 86 - "Community 86"
Cohesion: 0.17
Nodes (4): Manifest, Movie, UltraCode, UltraRoute

### Community 87 - "Community 87"
Cohesion: 0.22
Nodes (3): ReleaseAlert, releaseAlerts(), videoReleaseAlerts()

### Community 88 - "Community 88"
Cohesion: 0.20
Nodes (6): map(), ServerAddress, Parse, NeedsLanHttpApproval, Ok, Rejected

### Community 89 - "Community 89"
Cohesion: 0.20
Nodes (6): map(), ServerAddress, Parse, NeedsLanHttpApproval, Ok, Rejected

### Community 93 - "Community 93"
Cohesion: 0.15
Nodes (12): MediaError, AUTH_FAILED, BAD_RESPONSE, EXPIRED, FORBIDDEN, IDENTITY_MISMATCH, INSECURE_ADDRESS, NOT_FOUND (+4 more)

### Community 94 - "Community 94"
Cohesion: 0.15
Nodes (13): PairingError, BAD_RESPONSE, BLOCKED, BUSY, CODE_EXPIRED, DENIED, KEY_MISMATCH, NOT_ADVERTISING (+5 more)

### Community 96 - "Community 96"
Cohesion: 0.23
Nodes (6): AmpAction, EXPAND, QUEUE, SCREENSAVER, availableMiniActions(), AmpNavigationModelTest

### Community 97 - "Community 97"
Cohesion: 0.29
Nodes (4): HomeShelfColumns, homeShelfColumns(), selectHomeContinue(), HomeContentTest

### Community 98 - "Community 98"
Cohesion: 0.20
Nodes (4): ContentView, iOSApp, .body, SwiftUI

### Community 99 - "Community 99"
Cohesion: 0.20
Nodes (3): PlatformBackHandler(), I18n, TvMusicRuntime()

### Community 100 - "Community 100"
Cohesion: 0.29
Nodes (3): CorePlayable, directStreams(), encoded()

### Community 101 - "Community 101"
Cohesion: 0.23
Nodes (5): stableVideoServerState(), VideoServerState, AVAILABLE, UNAVAILABLE, UNKNOWN

### Community 104 - "Community 104"
Cohesion: 0.29
Nodes (3): TabletApps, TabletPlatform, AppCatalog

### Community 105 - "Community 105"
Cohesion: 0.29
Nodes (4): Pairing, CoreServer, parseCoreJson(), CoreEventStream

### Community 106 - "Community 106"
Cohesion: 0.22
Nodes (4): Manifest, Movie, UltraCode, UltraRoute

### Community 107 - "Community 107"
Cohesion: 0.24
Nodes (6): CategoryFeed, NEW, POPULAR, TOP_RATED, TRENDING, CategoryQueries

### Community 110 - "Community 110"
Cohesion: 0.24
Nodes (6): CategoryFeed, NEW, POPULAR, TOP_RATED, TRENDING, CategoryQueries

### Community 111 - "Community 111"
Cohesion: 0.18
Nodes (11): TmdbError, BAD_RESPONSE, NETWORK, NOT_CONFIGURED, NOT_FOUND, RATE_LIMITED, SERVER, UNAUTHORIZED (+3 more)

### Community 112 - "Community 112"
Cohesion: 0.24
Nodes (6): AppEntry, Device, DESKTOP, IPAD, TABLET, TV

### Community 114 - "Community 114"
Cohesion: 0.36
Nodes (7): error(), MediaEntry, MediaHttp, MediaPage, MediaRequest, MediaResponse, UrlConnectionMediaHttp

### Community 116 - "Community 116"
Cohesion: 0.27
Nodes (6): filterWatchlistKeys(), WatchlistFilter, ALL, MOVIES, TV, WatchlistFilterTest

### Community 118 - "Community 118"
Cohesion: 0.25
Nodes (7): AuraBoxIpad, AuthenticationServices, AVFoundation, Foundation, MobileVLCKit, Security, UIKit

### Community 120 - "Community 120"
Cohesion: 0.22
Nodes (9): AmpTab, Discover, Downloads, Home, Library, Liked, Radio, Recent (+1 more)

### Community 121 - "Community 121"
Cohesion: 0.25
Nodes (6): HomeMusicPlaylist, HomeAmpPlaylists(), shouldShowSportsWidget(), SportsHomeCard, sportsHomeCard(), SportsWidget()

### Community 125 - "Community 125"
Cohesion: 0.22
Nodes (9): SettingsSection, About, Connections, Language, Launcher, Modules, Sports, Status (+1 more)

### Community 128 - "Community 128"
Cohesion: 0.29
Nodes (5): AmpRoute, Artist, Collection, ServerLibrary, open()

### Community 129 - "Community 129"
Cohesion: 0.25
Nodes (8): EntryType, ALBUM, ARTIST, EPISODE, MOVIE, OTHER, SERIES, TRACK

### Community 134 - "Community 134"
Cohesion: 0.38
Nodes (3): ampCardSize(), CircleIcon(), SlidingTabs()

### Community 139 - "Community 139"
Cohesion: 0.33
Nodes (6): LibraryType, MOVIES, MUSIC, OTHER, SHOWS, MediaLibrary

### Community 140 - "Community 140"
Cohesion: 0.33
Nodes (5): ServerAccount, ServerKind, EMBY, JELLYFIN, PLEX

### Community 141 - "Community 141"
Cohesion: 0.33
Nodes (6): ContentVerdict, ARCHIVE, EXECUTABLE, HASH_MISMATCH, KNOWN_MALWARE, SAFE

### Community 144 - "Community 144"
Cohesion: 0.40
Nodes (4): ANDROID_HOME, DEVELOPER_DIR, JAVA_HOME, build-ipa.sh script

### Community 146 - "Community 146"
Cohesion: 0.40
Nodes (5): AmcEventKind, DOWNLOAD, HELLO, IGNORE, LIBRARY

### Community 150 - "Community 150"
Cohesion: 0.40
Nodes (5): AmcEventKind, DOWNLOAD, HELLO, IGNORE, LIBRARY

### Community 152 - "Community 152"
Cohesion: 0.50
Nodes (3): CoreResult, Error, Ok

### Community 153 - "Community 153"
Cohesion: 0.83
Nodes (4): CoreDiscovery, coreDiscovery(), findAuraCore(), findAuraCore()

### Community 154 - "Community 154"
Cohesion: 0.50
Nodes (3): ANDROID_HOME, JAVA_HOME, build-installers.sh script

### Community 157 - "Community 157"
Cohesion: 0.50
Nodes (4): AmpTab, Discover, Library, Playlists

### Community 162 - "Community 162"
Cohesion: 0.67
Nodes (3): MediaResult, Failure, Ok

## Knowledge Gaps
- **299 isolated node(s):** `Ok`, `Collection`, `Error`, `Ok`, `Ok` (+294 more)
  These have ≤1 connection - possible missing edges. (Counts symbols only; 860 node(s) total have ≤1 connection when file, concept and rationale nodes are included.)
- **100 thin communities (<3 nodes) omitted from report** — run `graphify query` to explore isolated nodes.

## Suggested Questions
_Questions this graph is uniquely positioned to answer:_

- **Why does `t()` connect `Community 45` to `Community 0`, `Community 1`, `Community 5`, `Community 7`, `Community 10`, `Community 11`, `Community 16`, `Community 17`, `Community 19`, `Community 22`, `Community 25`, `Community 28`, `Community 29`, `Community 33`, `Community 34`, `Community 37`, `Community 38`, `Community 40`, `Community 41`, `Community 42`, `Community 50`, `Community 52`, `Community 53`, `Community 54`, `Community 60`, `Community 73`, `Community 87`, `Community 90`, `Community 99`, `Community 100`, `Community 104`, `Community 126`?**
  _High betweenness centrality (0.151) - this node is a cross-community bridge._
- **Are the 20 inferred relationships involving `JSONObject` (e.g. with `.jsonBehavesLikeOrgJson()` and `.deezerChartAndLimits()`) actually correct?**
  _`JSONObject` has 20 INFERRED edges - model-reasoned connections that need verification._
- **What connects `Ok`, `Collection`, `Error` to the rest of the system?**
  _299 weakly-connected nodes found - possible missing edges._
- **Should `Community 0` be split into smaller, more focused modules?**
  _Cohesion score 0.05446224256292906 - nodes in this community are weakly interconnected._
- **Why does `JSONObject` connect `Community 34` to `Community 0`, `Community 2`, `Community 5`, `Community 7`, `Community 8`, `Community 17`, `Community 18`, `Community 19`, `Community 20`, `Community 27`, `Community 28`, `Community 33`, `Community 40`, `Community 56`, `Community 57`, `Community 58`, `Community 62`, `Community 63`, `Community 67`, `Community 109`?**
  _High betweenness centrality (0.079) - this node is a cross-community bridge._
- **Are the 11 inferred relationships involving `t()` (e.g. with `MorePage()` and `ReleaseNotificationBell()`) actually correct?**
  _`t()` has 11 INFERRED edges - model-reasoned connections that need verification._
- **Should `Community 1` be split into smaller, more focused modules?**
  _Cohesion score 0.043209876543209874 - nodes in this community are weakly interconnected._