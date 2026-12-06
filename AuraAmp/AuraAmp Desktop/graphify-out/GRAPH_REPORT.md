# Graph Report - AuraAmp Desktop  (2026-12-04)

## Corpus Check
- 136 files · ~89,752 words
- Verdict: corpus is large enough that graph structure adds value.
- Unclassified: 10 file(s) not represented in the graph (top: .xml 4, .properties 2, (none) 1)

## Summary
- 1659 nodes · 4962 edges · 89 communities (36 shown, 53 thin omitted)
- Extraction: 93% EXTRACTED · 7% INFERRED · 0% AMBIGUOUS · INFERRED: 341 edges (avg confidence: 0.77)
- Token cost: 0 input · 0 output

## Community Hubs (Navigation)
- Compose Layout Primitives
- User Profile Service
- Profile Avatar Gallery
- Top Dashboard Widgets
- Spotify Import Service
- Video Surface Rendering
- Snapshot Visual Verification
- Media Servers Service
- AuraPlay Casting Service
- Audio Quality Resolution
- AuraConnect Node Modules
- Internationalization & Icons
- Playlist Store & Sync
- Parametric Equalizer Presets
- Local Playback Bridge
- TV Focus & Modifiers
- AuraPlay Sync & Casting
- Android TV Audio Format
- Screensaver & Grid Animations
- Music Catalog Service
- AuraSnapshot Core Models
- AuraPlay LAN Media Server
- Deezer Blowfish Stream Proxy
- Android Companion Provider
- AuraCore TLS Pinning
- Desktop libVLC Audio Engine
- AuraCore Sync Service
- Desktop File & HTTP IO
- Android TV MainActivity
- Android TV ExoPlayer Engine
- TV Background Playback Service
- Navigation Rail Sections
- Shuffle & Repeat Controls
- Desktop AuraCore Repository
- Desktop Unit Test Suite
- libVLC Smoke Verification
- Equalizer UI Panel
- Aura Branding & Artwork
- Home Trending & Charts
- macOS Native Media Keys
- Static Test Audio Engine
- Music Engine Stream URLs
- ID3 & FLAC Metadata Reader
- Coil Network Artwork Loader
- AuraAmp Architecture & Branding
- AuraCore Library Contracts
- Player Bottom Dock UI
- Synchronized Lyrics Service
- Device Output & Settings UI
- Search Screen Components
- About & Help Screen
- Profile Avatar Image Decoder
- Aura Desktop Theme
- TV Runtime & Notifications
- Scoped Secure Storage
- Repeat Mode State
- AuraPlay Connection Phases
- Artist Showcase Screen
- Release Notifications Screen
- AuraBox Now Playing Publisher
- TV Remote Key Dispatch
- Deezer Trending Artists Filter
- First-Run Onboarding Steps
- Followed Artists Screen
- Desktop Image HTTP Client
- Android OkHttp Image Client

## God Nodes (most connected - your core abstractions)
1. `TrackItem` - 152 edges
2. `AuraAmpApp()` - 131 edges
3. `DesktopAuraPlayGateway` - 63 edges
4. `AuraScaffold()` - 51 edges
5. `User Profile Avatar Gallery` - 48 edges
6. `DesktopCatalogGateway` - 46 edges
7. `DesktopAuraCoreRepository` - 42 edges
8. `AuraPlayGateway` - 41 edges
9. `VlcAudioEngine` - 38 edges
10. `AlbumItem` - 37 edges

## Surprising Connections (you probably didn't know these)
- `Vibrant Orange (#FF7A00) 5-Bar Equalizer Waveform Motif with Soft Drop Shadow` --semantically_similar_to--> `AuraNavigationRail (68dp Left Icon Rail)`  [INFERRED] [semantically similar]
  desktop/icons/AuraAmp.png → README.md
- `AuraAmp App Icon (5-Bar #FF7A00 Audio Waveform Emblem)` --conceptually_related_to--> `AuraAmp Desktop (Kotlin & Compose Multiplatform Foundation)`  [INFERRED]
  desktop/icons/AuraAmp.png → README.md
- `AndroidTvAudioEngine` --implements--> `AudioEngine`  [EXTRACTED]
  androidTv/src/main/kotlin/no/aura/amp/tv/AndroidTvAudioEngine.kt → shared/src/commonMain/kotlin/no/aura/amp/desktop/audio/AudioEngine.kt
- `AndroidTvAudioEngine` --references--> `AudioFormatInfo`  [EXTRACTED]
  androidTv/src/main/kotlin/no/aura/amp/tv/AndroidTvAudioEngine.kt → shared/src/commonMain/kotlin/no/aura/amp/desktop/audio/AudioEngine.kt
- `AndroidTvAudioEngine` --references--> `PlaybackStatus`  [EXTRACTED]
  androidTv/src/main/kotlin/no/aura/amp/tv/AndroidTvAudioEngine.kt → shared/src/commonMain/kotlin/no/aura/amp/desktop/audio/AudioEngine.kt

## Import Cycles
- None detected.

## Communities (89 total, 53 thin omitted)

### Community 1 - "User Profile Service"
Cohesion: 0.11
Nodes (8): defaultFollowedArtists(), defaultProfiles(), FollowedArtist, InMemoryUserProfileStore, UserProfile, UserProfileStore, DesktopUserProfileStore, LoadedData

### Community 2 - "Profile Avatar Gallery"
Cohesion: 0.04
Nodes (49): Profile Avatar 0: Male Superhero in Dark Tech Armor with Glowing Cyan Accents, Profile Avatar 10: Cartoon Young Pirate Boy with Eyepatch and Skull-and-Crossbones Hat, Profile Avatar 11: Wide-Eyed Cartoon Girl Astronaut in Space Helmet, Profile Avatar 12: Smiling Fluffy Yellow One-Eyed Cartoon Monster, Profile Avatar 13: Cute Pastel Purple and Pink Cartoon Jellyfish Character, Profile Avatar 14: Cute Chibi Green Baby Dinosaur with Orange Spikes, Profile Avatar 15: Fluffy Pink Cartoon Kitten Wearing Purple Bow, Profile Avatar 16: Comic-Style Masked Vigilante Hero in Dark Bat-Eared Cowl and Armor (+41 more)

### Community 3 - "Top Dashboard Widgets"
Cohesion: 0.09
Nodes (25): defaultTopWidgets(), InMemoryTopWidgetStore, TopWidgetStore, TopWidgetType, ACTIVE_SOURCE, AUDIO_OUTPUT, CHARTS, DISCOVER_MIX (+17 more)

### Community 5 - "Spotify Import Service"
Cohesion: 0.11
Nodes (10): NoOpSpotifyImportGateway, SpotifyAuthStatus, SpotifyImportGateway, SpotifyImportResult, SpotifyPlaylistSummary, PlaylistField(), PlaylistSidebarItem(), PlaylistsScreen() (+2 more)

### Community 6 - "Video Surface Rendering"
Cohesion: 0.07
Nodes (15): DesktopLiveWallpaper(), BufferFormatCallbackAdapter, RenderCallback, DesktopLiveWallpaperResourceAnchor, extractBundledWallpaper(), decodeBase64Photo(), loadBundledProfileAvatar(), object@L15 (+7 more)

### Community 7 - "Snapshot Visual Verification"
Cohesion: 0.08
Nodes (32): main(), renderSnapshot(), MusicVideoItem, ArtistReleaseAlert, LyricsFetcher, ArtworkMotif, AMBER_HORIZON, CRIMSON_STAGE (+24 more)

### Community 8 - "Media Servers Service"
Cohesion: 0.13
Nodes (9): MediaServerKind, EMBY, JELLYFIN, PLEX, MediaServersGateway, MediaServerStatus, NoOpMediaServersGateway, PlexPinState (+1 more)

### Community 9 - "AuraPlay Casting Service"
Cohesion: 0.08
Nodes (5): AuraPlayGateway, AuraPlayQueueItem, AuraPlayRemoteState, NoOpAuraPlayGateway, PendingSasPrompt

### Community 10 - "Audio Quality Resolution"
Cohesion: 0.12
Nodes (8): ResolvedAudioStream, PreferredAudioQuality, AUTO, HIGH, LOSSLESS, NORMAL, DesktopCatalogGateway, DeezerSession

### Community 12 - "Internationalization & Icons"
Cohesion: 0.09
Nodes (6): AuraAmpI18n, t(), AuraAmpOnboardingOverlay(), OnboardingChoiceCard(), OnboardingPill(), OnboardingTextField()

### Community 13 - "Playlist Store & Sync"
Cohesion: 0.15
Nodes (5): defaultSamplePlaylists(), InMemoryPlaylistStore, PlaylistStore, UserPlaylist, DesktopPlaylistStore

### Community 14 - "Parametric Equalizer Presets"
Cohesion: 0.14
Nodes (6): builtInEqualizerPresets(), EqualizerPreset, EqualizerState, EqualizerStore, InMemoryEqualizerStore, DesktopEqualizerStore

### Community 16 - "TV Focus & Modifiers"
Cohesion: 0.10
Nodes (9): AuraPlayDevice, BrowseGenre, defaultBrowseGenres(), AuraScaffold(), OutputDevicePopover(), QuickPlaylistPopover(), BrowseScreen(), MusicVideosScreen() (+1 more)

### Community 20 - "Music Catalog Service"
Cohesion: 0.15
Nodes (5): ArtistShowcaseData, CatalogGateway, EclipseStatus, NoOpCatalogGateway, AlbumItem

### Community 21 - "AuraSnapshot Core Models"
Cohesion: 0.13
Nodes (7): main(), CatalogSearchResults, CompanionShelf, CompanionTrack, nextCompanionTracks(), ArtistSummary, AuraAmpApp()

### Community 23 - "Deezer Blowfish Stream Proxy"
Cohesion: 0.17
Nodes (4): AuraStreamProxy, Route, AuthenticatedHttp, DeezerStriped

### Community 29 - "AuraCore Sync Service"
Cohesion: 0.16
Nodes (4): AuraCoreRepository, DiscoveredCoreServer, NoOpAuraCoreRepository, AuraSyncSnapshot

### Community 34 - "Navigation Rail Sections"
Cohesion: 0.12
Nodes (16): RailSection, ABOUT, AUDIO, BROWSE, FOLLOWING, HOME, LIBRARY, LYRICS (+8 more)

### Community 40 - "libVLC Smoke Verification"
Cohesion: 0.13
Nodes (9): main(), writeTestWav(), PlaybackStatus, BUFFERING, ENDED, ERROR, IDLE, PAUSED (+1 more)

### Community 42 - "Equalizer UI Panel"
Cohesion: 0.19
Nodes (8): EqBandRow(), EqualizerPanel(), formatDb(), ProfileActionPill(), profileFieldColors(), ProfileGlassCard(), ProfileScreen(), ProfileStatTile()

### Community 43 - "Aura Branding & Artwork"
Cohesion: 0.20
Nodes (7): AuraAmpIcon(), AuraAmpLogoBadge(), AuraArtworkCanvas(), EqualizerBars(), currentClockDisplay(), ScreensaverOverlay(), LyricsScreen()

### Community 44 - "Home Trending & Charts"
Cohesion: 0.26
Nodes (10): ChartsRightPane(), ChartTabPill(), defaultFallbackTrendingArtists(), FavoritesRightPane(), HomeTrackRow(), HomeTrendingScreen(), OverviewRightPane(), PaneChip() (+2 more)

### Community 46 - "macOS Native Media Keys"
Cohesion: 0.22
Nodes (3): DesktopMediaKeys(), MacMediaCallback, MacMediaLibrary

### Community 50 - "Coil Network Artwork Loader"
Cohesion: 0.23
Nodes (3): AuraArtworkImage(), ConfigureAuraImageLoader(), createAuraImageHttpClient()

### Community 52 - "AuraAmp Architecture & Branding"
Cohesion: 0.21
Nodes (12): AuraAmp App Icon (5-Bar #FF7A00 Audio Waveform Emblem), Vibrant Orange (#FF7A00) 5-Bar Equalizer Waveform Motif with Soft Drop Shadow, ArtistShowcaseScreen (Mode A Alpha-Masked Portrait), AuraAmp Desktop (Kotlin & Compose Multiplatform Foundation), AuraNavigationRail (68dp Left Icon Rail), ContextHeaderRow (Top Bar Context Cards), Gradle Task :desktop:run, Gradle Task :desktop:snapshot (Off-Screen Snapshot) (+4 more)

### Community 53 - "AuraCore Library Contracts"
Cohesion: 0.26
Nodes (3): AuraCoreConnectionInfo, AuraCoreLibraryData, AuraCorePlaylist

### Community 54 - "Player Bottom Dock UI"
Cohesion: 0.24
Nodes (5): DesktopVolumeRocker(), OutputChipButton(), PlayerBottomBar(), TransportIconButton(), ScrobblerPlayButton()

### Community 55 - "Synchronized Lyrics Service"
Cohesion: 0.27
Nodes (8): LyricLine, LyricsResult, Found, Loading, Unavailable, NoOpLyricsFetcher, parseSyncedLrc(), DesktopLyricsFetcher

### Community 56 - "Device Output & Settings UI"
Cohesion: 0.30
Nodes (6): OutputDevice, AccentChipButton(), CompactField(), OutputDeviceCard(), SecondaryActionChip(), ServerDeviceScreen()

### Community 57 - "Search Screen Components"
Cohesion: 0.24
Nodes (6): SearchAlbumCard(), SearchArtistChip(), SearchScreen(), FlatAccentActionButton(), SessionQueueScreen(), TrackRowItem()

### Community 60 - "About & Help Screen"
Cohesion: 0.31
Nodes (6): AboutBulletCard(), AboutCard(), AboutMetaChip(), AboutScreen(), HelpRow(), ShortcutRow()

### Community 61 - "Profile Avatar Image Decoder"
Cohesion: 0.33
Nodes (3): AuraProfileAvatarImage(), decodeBase64Photo(), loadBundledProfileAvatar()

### Community 65 - "Repeat Mode State"
Cohesion: 0.36
Nodes (4): RepeatMode, ALL, OFF, ONE

### Community 66 - "AuraPlay Connection Phases"
Cohesion: 0.25
Nodes (8): AuraPlayPhase, AWAITING_APPROVAL, CONFIRM_SAS, CONNECTED, CONNECTING, FAILED, IDLE, SCANNING

### Community 67 - "Artist Showcase Screen"
Cohesion: 0.50
Nodes (5): AlbumCoverTile(), ArtistShowcaseScreen(), FollowBadge(), NewReleaseModule(), PopularTrackRow()

### Community 76 - "First-Run Onboarding Steps"
Cohesion: 0.40
Nodes (5): OnboardingStep, CHOOSE, RESTORE_CORE, START_FRESH, TRANSFER_DEVICE

## Knowledge Gaps
- **123 isolated node(s):** `IDLE`, `BUFFERING`, `PLAYING`, `PAUSED`, `ENDED` (+118 more)
  These have ≤1 connection - possible missing edges or undocumented components. (Counts symbols only; 371 node(s) total have ≤1 connection when file, concept and rationale nodes are included.)
- **53 thin communities (<3 nodes) omitted from report** — run `graphify query` to explore isolated nodes.

## Suggested Questions
_Questions this graph is uniquely positioned to answer:_

- **Why does `TrackItem` connect `AuraPlay Sync & Casting` to `Compose Layout Primitives`, `Compose Interaction State`, `Spotify Import Service`, `Snapshot Visual Verification`, `Media Servers Service`, `AuraPlay Casting Service`, `Audio Quality Resolution`, `AuraConnect Node Modules`, `Playlist Store & Sync`, `TV Focus & Modifiers`, `Android TV Audio Format`, `Music Catalog Service`, `AuraSnapshot Core Models`, `Canvas Waveform Animations`, `Desktop libVLC Audio Engine`, `AuraCore Sync Service`, `Desktop File & HTTP IO`, `Android TV ExoPlayer Engine`, `Shuffle & Repeat Controls`, `Atomic JSON Persistence`, `Desktop Unit Test Suite`, `Test Assertions & Crypto`, `libVLC Smoke Verification`, `Aura Branding & Artwork`, `Home Trending & Charts`, `Static Test Audio Engine`, `Music Engine Stream URLs`, `Desktop Spotify OAuth Callback`, `AuraCore Library Contracts`, `Player Bottom Dock UI`, `Search Screen Components`, `AuraConnect UDP & Bundle IO`, `Artist Showcase Screen`, `Transport Play/Pause Actions`, `Deezer Trending Artists Filter`, `Queue Preservation Logic`?**
  _High betweenness centrality (0.185) - this node is a cross-community bridge._
- **Are the 48 inferred relationships involving `User Profile Avatar Gallery` (e.g. with `Profile Avatar 0: Male Superhero in Dark Tech Armor with Glowing Cyan Accents` and `Profile Avatar 10: Cartoon Young Pirate Boy with Eyepatch and Skull-and-Crossbones Hat`) actually correct?**
  _`User Profile Avatar Gallery` has 48 INFERRED edges - model-reasoned connections that need verification._
- **What connects `IDLE`, `BUFFERING`, `PLAYING` to the rest of the system?**
  _123 weakly-connected nodes found - possible documentation gaps or missing edges._
- **Should `Compose Layout Primitives` be split into smaller, more focused modules?**
  _Cohesion score 0.07723855092276145 - nodes in this community are weakly interconnected._
- **Why does `AuraAmpApp()` connect `AuraSnapshot Core Models` to `User Profile Service`, `Top Dashboard Widgets`, `Spotify Import Service`, `Video Surface Rendering`, `Snapshot Visual Verification`, `Media Servers Service`, `AuraPlay Casting Service`, `AuraConnect Node Modules`, `Internationalization & Icons`, `Playlist Store & Sync`, `Parametric Equalizer Presets`, `Local Playback Bridge`, `TV Focus & Modifiers`, `AuraPlay Sync & Casting`, `Music Catalog Service`, `Playback Transport Commands`, `AuraCore Sync Service`, `Android TV MainActivity`, `Shuffle & Repeat Controls`, `Desktop AuraCore Repository`, `Local Handoff & ARL Sync`, `Home Trending & Charts`, `Static Test Audio Engine`, `Coil Network Artwork Loader`, `AuraCore Library Contracts`, `Synchronized Lyrics Service`, `Device Output & Settings UI`, `Desktop Window Entrypoint`, `Aura Desktop Theme`, `Device Pairing Actions`, `Deezer Trending Artists Filter`?**
  _High betweenness centrality (0.113) - this node is a cross-community bridge._
- **Should `User Profile Service` be split into smaller, more focused modules?**
  _Cohesion score 0.10509803921568628 - nodes in this community are weakly interconnected._
- **Why does `AudioEngine` connect `Shuffle & Repeat Controls` to `Android TV ExoPlayer Engine`, `Repeat Mode State`, `Transport Play/Pause Actions`, `libVLC Smoke Verification`, `Queue Preservation Logic`, `Static Test Audio Engine`, `AuraPlay Sync & Casting`, `Android TV Audio Format`, `AuraSnapshot Core Models`, `Desktop libVLC Audio Engine`?**
  _High betweenness centrality (0.040) - this node is a cross-community bridge._