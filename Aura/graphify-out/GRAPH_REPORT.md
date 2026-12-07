# Graph Report - AuraCore  (2026-12-06)

## Corpus Check
- 257 files · ~335,711 words
- Verdict: corpus is large enough that graph structure adds value.
- Unclassified: 8 file(s) not represented in the graph (top: .ttf 3, (none) 2, .css 1)

## Summary
- 2870 nodes · 11462 edges · 112 communities (101 shown, 11 thin omitted)
- Extraction: 82% EXTRACTED · 18% INFERRED · 0% AMBIGUOUS · INFERRED: 2019 edges (avg confidence: 0.84)
- Token cost: unavailable for local Codex semantic extraction

## Community Hubs (Navigation)
- go_pkg_strings
- Ui · app.js
- Web · writeErr()
- Home · newService()
- Energy · Service
- Web · Server
- Matter · aura-bridge.mjs
- Home · Service
- Jarvis · Supervisor
- Home · mqttClient
- Amc · Service
- Web · .Handler()
- Matter · Helper
- Web · .linkClaim()
- Web · .backupDownload()
- Liveguard · DeviceHTTPS
- Liveguard · StartDeviceHTTP()
- Automate · automate_test.go
- Config · Store
- Sentinel · BehavioralBaselineStore
- Sentinel · .run()
- Sentinel · SentinelJarvisService
- Mac · AuraCoreMenuBar
- Auracore Guard · run()
- Web · dnsModule
- Web · mediaView
- Web · .tailnetJoin()
- Auracore · run()
- Native · libsentinel_auraguard.h
- Media · Service
- Web · securityServer()
- Media · tmdb
- Library · Library
- Media · organize.go
- Media · media/library.go
- Home · SonosLanBridge
- Sentinel · SentinelDashboardState
- Smoke · identityStore
- Core · Host
- Core · Log
- Dnsfilter · lists.go
- Remote · Hub
- Library · Index
- Home · Snapshot
- Media · classify.go
- Mac · AuraCoreMenuBar
- Sentinel · AuraGuardBridge
- Core · Kernel
- Dnsfilter · .Resolve()
- Library · bench_test.go
- Dnsfilter · msg.go
- Web · TestClassifyPhoto()
- Metadata · MusicBrainz
- Sentinel · NetworkOptimizerAndShield
- Auraconnect · Store
- Home · encodeTuyaLANPacket()
- Database · DB
- Web · .mediaView()
- Network · TailscaleNode
- Dnsfilter · stats.go
- Dnsfilter · Filter
- Sentinel · PlatformNetworkBackend
- Amc · views
- sync.Mutex
- Config · Config
- Info · Service
- AuraCore Build Roadmap
- KeyPair
- Auraconnect · Hub
- Home · castConn
- Network · DeviceKeys
- Sentinel · SelfPatchingPipeline
- Core · .Run()
- Dnsfilter · testFilter()
- Amc · gzip.go
- Auraconnect · AllowsProfile()
- Auracore · AuraGuard Pilot in AuraCore
- Core · Home
- Dnsfilter · upstreams
- Dnsfilter · clients
- Library · Artist
- Amc · hub
- AuraConnect Protocol
- Backup · Create()
- Home · .dirigeraCall()
- Config · MediaManager
- Home · Device
- secretkeyspec
- Ui · setup.js
- Amc · AuraMusic Browser Library
- AuraCore Ecosystem Hub
- Home · newHueService()
- Ui · AuraCore Admin Frame
- AuraCore Server API
- Home · newNestService()
- Web · .nestCallback()
- Auth · VerifyTOTP()
- Auracore Guard · AuraGuard Test Host
- Energy · newTestService()
- Guard · blob()
- Liveguard · deviceRouteAllowed()
- Ui · AuraCore app logo
- Ui · Open Aura ring with dot
- Scripts · release.sh
- Auth · HashRecoveryCode()
- Fonts · Poppins Font License
- github.com/AwesomeDadNO/AuraSystem/AuraCore
- Scripts · build-macos.sh
- Scripts · build-windows.sh

## God Nodes (most connected - your core abstractions)
1. `Server` - 292 edges
2. `writeErr()` - 134 edges
3. `writeJSON()` - 133 edges
4. `t()` - 118 edges
5. `h()` - 94 edges
6. `Service` - 79 edges
7. `api()` - 55 edges
8. `readJSON()` - 54 edges
9. `renderPage()` - 54 edges
10. `btn()` - 51 edges

## Surprising Connections (you probably didn't know these)
- `Device and Profile Scopes` --semantically_similar_to--> `Device Profile Grants`  [INFERRED] [semantically similar]
  cmd/auracore/AURAGUARD-PILOT.md → API.md
- `serveRecords()` --references--> `Hub`  [EXTRACTED]
  cmd/auracore-guard/main.go → internal/auraconnect/hub.go
- `coreReadOnlyOperation()` --references--> `Hub`  [EXTRACTED]
  cmd/auracore-guard/profile_operation.go → internal/auraconnect/hub.go
- `coreTestOperation()` --references--> `Hub`  [EXTRACTED]
  cmd/auracore-guard/profile_operation.go → internal/auraconnect/hub.go
- `run()` --calls--> `NewHub()`  [EXTRACTED]
  cmd/auracore/main.go → internal/auraconnect/hub.go

## Import Cycles
- None detected.

## Communities (112 total, 11 thin omitted)

### Community 0 - "go_pkg_strings"
Cohesion: 0.05
Nodes (43): AuraProfile, CoreBundle, deviceScopeKey, GlobalPreferences, PairedCoreInfo, ProfileCredentials, profileEventScopeKey, TrustedPeerDevice (+35 more)

### Community 1 - "Ui · app.js"
Cohesion: 0.07
Nodes (167): addMenu(), alertBar(), answer(), api(), applyStatic(), ask(), automationEditor(), draw() (+159 more)

### Community 2 - "Web · writeErr()"
Cohesion: 0.06
Nodes (10): readJSON(), EncodeKey(), addKnown(), cleanDomains(), lanAddresses(), readJSON(), writeErr(), writeJSON() (+2 more)

### Community 3 - "Home · newService()"
Cohesion: 0.05
Nodes (63): fakeHA, TestLibraryFollowsTheModuleSwitch(), Page(), New(), flacFile(), pngImage(), TestChangedAndRunPicksUpNewFiles(), TestPage() (+55 more)

### Community 4 - "Energy · Service"
Cohesion: 0.07
Nodes (34): EnergyConfig, SmartCharge, cacheEntry, Account, Charger, easeeTokens, PricePoint, Service (+26 more)

### Community 5 - "Web · Server"
Cohesion: 0.08
Nodes (12): photoPurpose(), writeFileAtomic(), describeKinds(), similarGroups(), similarOf(), roomFrom(), cleanSegment(), photoMeta (+4 more)

### Community 6 - "Matter · aura-bridge.mjs"
Cohesion: 0.05
Nodes (53): addDevice(), aggregator, bridged, bridgeName, commands, DEVICE, discriminator, epID() (+45 more)

### Community 7 - "Home · Service"
Cohesion: 0.08
Nodes (10): HueBridge, MQTTConfig, NestConfig, Action, HomeEvent, nestDevice, nestTokenAnswer, Service (+2 more)

### Community 8 - "Jarvis · Supervisor"
Cohesion: 0.06
Nodes (16): rot, Sealer, Sealer, upper, Vault, eachSecret(), hasPlainSecrets(), openSecrets() (+8 more)

### Community 9 - "Home · mqttClient"
Cohesion: 0.06
Nodes (33): mqttClient, mqttEntity, mqttMessage, mqttState, flacDuration(), mp3Duration(), mp4Duration(), oggDuration() (+25 more)

### Community 10 - "Amc · Service"
Cohesion: 0.11
Nodes (14): pageJSON, Router, Service, mustJSON(), maxInt(), minInt(), page(), paging() (+6 more)

### Community 11 - "Web · .Handler()"
Cohesion: 0.11
Nodes (10): WithDeviceScope(), WithProfileEventScope(), BearerToken(), DeviceOnly(), crossSite(), encrypted(), isLoopbackHost(), isLoopbackIP() (+2 more)

### Community 12 - "Matter · Helper"
Cohesion: 0.08
Nodes (13): HueBridgeFound, MatterBackend, MatterDevice, freePort(), New(), NewBridge(), randomToken(), BridgeCommand (+5 more)

### Community 13 - "Web · .linkClaim()"
Cohesion: 0.08
Nodes (14): Code, DeviceManager, Sessions, Event, failures, Guard, VerifyPassword(), KeyProtection() (+6 more)

### Community 14 - "Web · .backupDownload()"
Cohesion: 0.07
Nodes (16): ensureIdentity(), DecodeKey(), DeriveKey(), NewSalt(), Open(), TestGuardedLibraryLinkIsBoundToDeviceAndResource(), Expiry(), For() (+8 more)

### Community 15 - "Liveguard · DeviceHTTPS"
Cohesion: 0.06
Nodes (23): writeOffer(), guardedHello(), requireLocalBind(), requireLoopback(), Start(), TestDeviceBindRequiresAnExplicitLocalAddress(), saveDeviceLinks(), StartPairingHTTPS() (+15 more)

### Community 16 - "Liveguard · StartDeviceHTTP()"
Cohesion: 0.07
Nodes (29): TestVaultSealsForOnePurpose(), IsSealed(), NewVault(), TestInstalledWorkerFollowsGuardAndStops(), New(), TestMissingInstallationIsReportedWithoutClaimingProtection(), TestMissingVaultCannotStartWorker(), deviceHTTPGate() (+21 more)

### Community 17 - "Automate · automate_test.go"
Cohesion: 0.12
Nodes (24): Engine, recorder, Automation, AutomationOnly, AutomationStep, AutomationTrigger, SceneStep, Check() (+16 more)

### Community 18 - "Config · Store"
Cohesion: 0.09
Nodes (32): Store, fakeBroker, TestClaimBindsValidatedApplicationAndRetainsHardwareType(), NewSessions(), TestDeviceManagerPairing(), TestInvitationKeepsRestrictedProfileGrant(), NewDeviceManager(), Open() (+24 more)

### Community 19 - "Sentinel · BehavioralBaselineStore"
Cohesion: 0.09
Nodes (6): SessionKeyMaterial, AnomalyReport, BehavioralBaselineStore, TrafficSample, DnsResolutionResult, LocalAdGuardDnsEngine

### Community 20 - "Sentinel · .run()"
Cohesion: 0.14
Nodes (13): QoSPriority, BACKGROUND_BACKUP, REALTIME_AUDIO, REALTIME_CONTROL, VIDEO_STREAM, CommandExecutor, CommandResult, DryRunCommandExecutor (+5 more)

### Community 21 - "Sentinel · SentinelJarvisService"
Cohesion: 0.15
Nodes (7): AuraCoreSentinelIntegration, main(), SentinelJarvisService, SentinelMode, DRY_RUN, LIVE, SentinelJarvisTest

### Community 22 - "Mac · AuraCoreMenuBar"
Cohesion: 0.11
Nodes (3): AppKit, Foundation, AuraCoreMenuBar

### Community 23 - "Auracore Guard · run()"
Cohesion: 0.11
Nodes (22): profileBindings, testPlayback, TestCoreReadOnlyOperation(), authenticated(), main(), run(), server(), serveRecords() (+14 more)

### Community 24 - "Web · dnsModule"
Cohesion: 0.09
Nodes (9): Defaulter, Module, named, optIn, TestModuleIDsCannotTakeCoreAddresses(), dnsModule, energyModule, mediaModule (+1 more)

### Community 25 - "Web · mediaView"
Cohesion: 0.11
Nodes (16): MimeType(), OrderVersions(), TestOrderVersions(), TestRatings(), parseRating(), rawSuffix(), showPoster(), TrackInfo (+8 more)

### Community 26 - "Web · .tailnetJoin()"
Cohesion: 0.13
Nodes (10): Device, HashToken(), NewToken(), ClientApplicationTags(), DeviceApplication(), remoteDeviceProfile(), applicationTag(), nodesOf() (+2 more)

### Community 27 - "Auracore · run()"
Cohesion: 0.09
Nodes (27): banner(), fatal(), main(), openBrowser(), restartSelf(), run(), runningCore(), setupLog() (+19 more)

### Community 28 - "Native · libsentinel_auraguard.h"
Cohesion: 0.07
Nodes (22): _check_for_64_bit_pointer_matching_GoInt, GoChan, GoComplex128, GoComplex64, GoFloat32, GoFloat64, GoInt, GoInt16 (+14 more)

### Community 29 - "Media · Service"
Cohesion: 0.17
Nodes (7): MediaFolder, Folders(), rootsKey(), tmdbKey(), FolderStatus, Service, Status

### Community 30 - "Web · securityServer()"
Cohesion: 0.14
Nodes (24): HashPassword(), TestPasswordHashing(), Open(), TestDatabaseSyncEngine(), New(), TestAutomationsAreSavedAndRunOnAFilmStart(), TestCoreCollectsEventsAndGatesModules(), TestDNSFilterModule() (+16 more)

### Community 31 - "Media · tmdb"
Cohesion: 0.19
Nodes (9): fresh(), keepRating(), pick(), yearOf(), EpisodeMeta, Meta, metaEntry, tmdb (+1 more)

### Community 32 - "Library · Library"
Cohesion: 0.15
Nodes (8): readCover(), cleanDirs(), Scan(), TestIndexListsSearchesAndOpensMusicByOpaqueID(), TestScanSkipsSymlinksThatCouldEscapeMusicDir(), TestCleanDirsDropsNestedAndMissing(), coverCall, Library

### Community 33 - "Media · organize.go"
Cohesion: 0.17
Nodes (17): IsAudio(), IsVideo(), exists(), isYear(), moveFile(), newID(), newOrganizer(), removeEmpty() (+9 more)

### Community 34 - "Media · media/library.go"
Cohesion: 0.19
Nodes (18): fold(), applyNFO(), buildIndex(), itoa(), makeID(), movieKey(), normLang(), scanFolder() (+10 more)

### Community 35 - "Home · SonosLanBridge"
Cohesion: 0.14
Nodes (6): sonosGroup, SonosLanBridge, NewSonosLanBridge(), TestSonosSOAPCommandFormatting(), sonosAddr(), xmlValue()

### Community 36 - "Sentinel · SentinelDashboardState"
Cohesion: 0.12
Nodes (13): DeviceTrustState, QUARANTINED, REKEYING, TRUSTED, PatchRecord, AuraCoreNavItem, DeviceUiEntry, SecurityReport (+5 more)

### Community 37 - "Smoke · identityStore"
Cohesion: 0.13
Nodes (9): checkPlayback(), checkRecordTransport(), enroll(), main(), require(), response(), pilotHello(), identityStore (+1 more)

### Community 38 - "Core · Host"
Cohesion: 0.18
Nodes (8): Access, Host, route, Who, testGate(), WhoFrom(), WithWho(), roomPhotoPath()

### Community 39 - "Core · Log"
Cohesion: 0.13
Nodes (15): Event, Filter, Gate, Log, NewLog(), TestEventLogEncryptsDetails(), TestEventLogForgetsOldEvents(), TestEventLogStoresQueriesAndStreams() (+7 more)

### Community 40 - "Dnsfilter · lists.go"
Cohesion: 0.14
Nodes (12): blocker, Config, Device, List, Check(), fixListen(), safeFile(), TestCheckConfig() (+4 more)

### Community 41 - "Remote · Hub"
Cohesion: 0.14
Nodes (6): Client, dummyClient, Hub, QueueItem, RemoteCommand, SessionState

### Community 42 - "Library · Index"
Cohesion: 0.19
Nodes (7): trackJSON, Fold(), fold(), Index, SearchResult, Track, trackDir

### Community 43 - "Home · Snapshot"
Cohesion: 0.14
Nodes (15): AuraScene, CinemaMode, MatterBridge, SmartHome, CastStatus, DirigeraStatus, HueStatus, MatterStatus (+7 more)

### Community 44 - "Media · classify.go"
Cohesion: 0.28
Nodes (17): anyDir(), atoi(), Classify(), cleanTitle(), episodeGuess(), homeGuess(), movieGuess(), musicVideoGuess() (+9 more)

### Community 45 - "Mac · AuraCoreMenuBar"
Cohesion: 0.17
Nodes (11): -itemaction, AuraCoreMenuBar, -applicationDidFinishLaunching, -applicationWillTerminate, -openDashboard, -quitAuraCore, -refreshStatus, -restartServer (+3 more)

### Community 47 - "Core · Kernel"
Cohesion: 0.20
Nodes (6): ModuleConfig, entry, Kernel, memSettings, ModuleInfo, Settings

### Community 48 - "Dnsfilter · .Resolve()"
Cohesion: 0.18
Nodes (6): Verdict, localClient(), localName(), ptrAddr(), typeName(), safeSearchTarget()

### Community 49 - "Library · bench_test.go"
Cohesion: 0.17
Nodes (15): benchIndex(), BenchmarkAlbumsRecent(), BenchmarkBuildIndex(), BenchmarkDownscale(), BenchmarkFind(), BenchmarkFindAlbum(), TestAlbumsUnderSiblings(), TestFindAlbumAndTrackFolded() (+7 more)

### Community 50 - "Dnsfilter · msg.go"
Cohesion: 0.18
Nodes (7): cache, blockedReply(), buildQuery(), cacheKey(), reply(), truncate(), udpLimit()

### Community 51 - "Web · TestClassifyPhoto()"
Cohesion: 0.20
Nodes (15): makeThumbnail(), cameraMade(), classifyPhoto(), dHash(), exifHasCamera(), statsOf(), encodeJPEG(), encodePNG() (+7 more)

### Community 52 - "Metadata · MusicBrainz"
Cohesion: 0.21
Nodes (8): discoverAlbum, discoverSong, markAlbums(), songKey(), Album, MusicBrainz, releaseGroup, Song

### Community 53 - "Sentinel · NetworkOptimizerAndShield"
Cohesion: 0.18
Nodes (3): DeviceTelemetry, NetworkHealthSnapshot, NetworkOptimizerAndShield

### Community 54 - "Auraconnect · Store"
Cohesion: 0.24
Nodes (8): AuraSnapshot, ProfileContent, Store, seedTestProfiles(), emptyProfileContent(), profileContent(), defaultSnapshot(), NewStore()

### Community 55 - "Home · encodeTuyaLANPacket()"
Cohesion: 0.15
Nodes (14): TuyaDevice, tuyaLANMessage, aesECBDecrypt(), aesECBEncrypt(), decodeTuyaLANPacket(), encodeTuyaLANPacket(), listenTuyaUDP(), parseTuyaUDPBroadcast() (+6 more)

### Community 56 - "Database · DB"
Cohesion: 0.14
Nodes (6): DB, MediaProgress, ProfileTMDBRules, SyncEvent, ensureColumn(), maxAgeRatingSanitized()

### Community 57 - "Web · .mediaView()"
Cohesion: 0.18
Nodes (7): UserProfile, CountryFromLocale(), LangFromLocale(), paged(), pageJSON(), whoFrom(), mediaWho

### Community 58 - "Network · TailscaleNode"
Cohesion: 0.18
Nodes (8): listenLoopback(), Tailscale, serve(), TestHTTPSUsesActualMagicDNSIdentityAndRequiresCertificates(), prepareTailnetHTTPS(), tailnetHTTPSDomain(), deviceTag(), TailscaleNode

### Community 59 - "Dnsfilter · stats.go"
Cohesion: 0.25
Nodes (7): Count, Query, stats, StatsView, bump(), newStats(), top()

### Community 60 - "Dnsfilter · Filter"
Cohesion: 0.20
Nodes (5): Filter, ListState, Status, suffixSet, listenProblem()

### Community 61 - "Sentinel · PlatformNetworkBackend"
Cohesion: 0.12
Nodes (3): PlatformNetworkBackend, PlatformNetworkBackend, PlatformNetworkBackend

### Community 62 - "Amc · views"
Cohesion: 0.25
Nodes (5): albumJSON, views, Album, coverSource, Signer

### Community 63 - "sync.Mutex"
Cohesion: 0.13
Nodes (9): searchSlot, fakeChargers, tuyaLANState, ListenDiscovery(), DiscoveryListener, codePairState, dnsState, fakeTailscale (+1 more)

### Community 64 - "Config · Config"
Cohesion: 0.13
Nodes (12): Admin, AMCConfig, AuraBoxSettings, AuraSyncConfig, BackupConfig, Config, Dashboard, MetadataConfig (+4 more)

### Community 65 - "Info · Service"
Cohesion: 0.20
Nodes (9): InfoConfig, TransitStop, Day, Departure, Hour, Place, Service, StopDepartures (+1 more)

### Community 66 - "AuraCore Build Roadmap"
Cohesion: 0.15
Nodes (15): AuraCore Build Roadmap, AuraGuard DNS Filter, AuraHome Automations, Media Folder Uploads, Pinned HTTPS, SMB and Time Machine, Windows Service Installer, Admin Module Pages and Switches (+7 more)

### Community 68 - "Auraconnect · Hub"
Cohesion: 0.30
Nodes (4): Envelope, Hub, subscriptionKey, currentDeviceScope()

### Community 69 - "Home · castConn"
Cohesion: 0.18
Nodes (9): CastDevice, castConn, castState, castDecode(), castDial(), castEncode(), castStatus(), pbString() (+1 more)

### Community 70 - "Network · DeviceKeys"
Cohesion: 0.31
Nodes (5): cleanDescription(), TestManagedClientTagsExcludeCoreEvenIfLegacyDefaultChanged(), TestDeviceKeysMintsSingleUseTaggedKeys(), DeviceKeys, TailnetDevice

### Community 72 - "Core · .Run()"
Cohesion: 0.15
Nodes (4): Runner, sample, StartTuyaDiscovery(), homeModule

### Community 73 - "Dnsfilter · testFilter()"
Cohesion: 0.22
Nodes (10): answer(), fakeDNS(), itoa(), query(), testFilter(), TestHiddenQueries(), TestNewDeviceAndListen(), TestResolve() (+2 more)

### Community 74 - "Amc · gzip.go"
Cohesion: 0.24
Nodes (4): gzipWriter, acceptsGzip(), compress(), skipCompress()

### Community 75 - "Auraconnect · AllowsProfile()"
Cohesion: 0.35
Nodes (6): DeviceScope, Hello, TestGuardedAmpLibraryUsesSelectedProfile(), AllowsProfile(), CanonicalProfile(), SelectProfile()

### Community 76 - "Auracore · AuraGuard Pilot in AuraCore"
Cohesion: 0.20
Nodes (12): AuraGuard Pilot in AuraCore, Local Hybrid Payload Signatures, Media Range Continuation, Mutually Authenticated HTTPS, Pinned Device Enrollment, Sentinel Jarvis Worker Supervision, Device Pairing Registry, Confirmed Enrollment Baseline (+4 more)

### Community 77 - "Core · Home"
Cohesion: 0.32
Nodes (5): Home, known, Thing, changes(), diff()

### Community 78 - "Dnsfilter · upstreams"
Cohesion: 0.21
Nodes (8): upstream, upstreams, New(), newCache(), loadClients(), newUpstreams(), parseUpstream(), plainAddr()

### Community 79 - "Dnsfilter · clients"
Cohesion: 0.22
Nodes (3): clients, SeenDevice, writeFileAtomic()

### Community 80 - "Library · Artist"
Cohesion: 0.31
Nodes (5): artistJSON, best(), match(), Artist, folded

### Community 81 - "Amc · hub"
Cohesion: 0.27
Nodes (4): event, hub, subscriber, Stats

### Community 82 - "AuraConnect Protocol"
Cohesion: 0.20
Nodes (10): AuraConnect Permissions, AuraConnect Protocol, AuraCoreLink Client Migration, Encrypted Photo Backup and Sorting, HTTPS Hello, Call and Event Stream, Legacy API Compatibility, Operation and Push Model, Profile Data and Legacy Profile Migration (+2 more)

### Community 83 - "Backup · Create()"
Cohesion: 0.22
Nodes (6): Backup, Item, Manifest, Create(), safeName(), TestSafeNames()

### Community 84 - "Home · .dirigeraCall()"
Cohesion: 0.33
Nodes (4): DirigeraHub, dirigeraDevice, dirigeraBase(), dirigeraClient()

### Community 85 - "Config · MediaManager"
Cohesion: 0.20
Nodes (10): MediaAccess, MediaDisplay, MediaManager, MediaOrganize, MediaPlayback, Choose(), langKey(), SameLang() (+2 more)

### Community 86 - "Home · Device"
Cohesion: 0.24
Nodes (7): Device, haState, MediaInfo, bridgeDevices(), TestBridgeDevices(), validPasscode(), bridgeState

### Community 88 - "Ui · setup.js"
Cohesion: 0.67
Nodes (8): choose(), fresh(), h(), post(), render(), restore(), shell(), waitForRestart()

### Community 89 - "Amc · AuraMusic Browser Library"
Cohesion: 0.39
Nodes (8): AMC Music Library Endpoints, Album and Artist Cards, Audio Queue and Media Session, AuraMusic Browser Library, Hash-Based Library Router, Library API Client, Library Browse and Search Views, Track Table

### Community 90 - "AuraCore Ecosystem Hub"
Cohesion: 0.25
Nodes (8): Tailnet Discovery, AuraCore Ecosystem Hub, AuraMusic Companion Engine, AuraRemote Session State Hub, Embedded Tailscale Node, Multi-Platform Installation, Smart Home Integration, AuraMediaEngine Module

### Community 91 - "Home · newHueService()"
Cohesion: 0.29
Nodes (6): fakeBridge, equalJSON(), newHueService(), TestDiscoverHueKeepsPrivateAddresses(), TestHueActionsAndCinema(), TestHuePairAndSnapshot()

### Community 92 - "Ui · AuraCore Admin Frame"
Cohesion: 0.25
Nodes (8): AuraCore Setup Page, Localized Setup Wizard, Administrator Login Overlay, AuraCore Admin Frame, Notification and Account Menus, Room, Device and Media Search, Two-Factor Admin Login, First-Run Setup and Admin Dashboard

### Community 93 - "AuraCore Server API"
Cohesion: 0.29
Nodes (7): Admin and Device Authentication, AuraCore Server API, Coretex v1 Event Journal, Device Profile Grants, UDP Discovery, Device and Profile Scopes, AuraSync SQLite Journal

### Community 94 - "Home · newNestService()"
Cohesion: 0.33
Nodes (5): fakeGoogle, NestAuthLink(), newNestService(), TestNestCommandsAndEvents(), TestNestLinkAndDevices()

### Community 96 - "Auth · VerifyTOTP()"
Cohesion: 0.43
Nodes (7): NewTOTPSecret(), TestTOTPMatchesRFC6238(), TestVerifyTOTP(), TOTPCode(), TOTPCounter(), totpFromKey(), VerifyTOTP()

### Community 97 - "Auracore Guard · AuraGuard Test Host"
Cohesion: 0.33
Nodes (6): AuraGuard Test Host, Client Certificate Renewal, Guarded Playback Smoke Test, Isolated Test Enrollment, Ordered Record Key Rotation, Test Identity Persistence

### Community 98 - "Energy · newTestService()"
Cohesion: 0.40
Nodes (5): newTestService(), priceDay(), TestChargersAndSmartCharging(), TestPricesVATAndCurrent(), TestTibberPriceUsageAndLive()

### Community 99 - "Guard · blob()"
Cohesion: 0.60
Nodes (4): blob(), fromBlob(), protect(), unprotect()

### Community 100 - "Liveguard · deviceRouteAllowed()"
Cohesion: 0.50
Nodes (5): devicePathID(), deviceReadRoute(), deviceRouteAllowed(), TestLibraryFileDetailsAreReadOnlyAndConfined(), TestSupportedBoxRoutesKeepExplicitBoundaries()

### Community 101 - "Ui · AuraCore app logo"
Cohesion: 0.50
Nodes (4): AuraCore app logo, Orange open orbit with detached dot, Rounded dark green-to-black tile, Three orange server rows with indicator cutouts

### Community 102 - "Ui · Open Aura ring with dot"
Cohesion: 0.67
Nodes (4): Open Aura ring with dot, AuraCore mark, Light-to-deep orange gradient, Three server layers with status lights

### Community 103 - "Scripts · release.sh"
Cohesion: 0.67
Nodes (3): build(), GOTMPDIR, release.sh script

### Community 104 - "Auth · HashRecoveryCode()"
Cohesion: 1.00
Nodes (3): HashRecoveryCode(), NewRecoveryCodes(), TestRecoveryCodes()

### Community 105 - "Fonts · Poppins Font License"
Cohesion: 0.67
Nodes (3): Font Distribution Conditions, Poppins Font License, SIL Open Font License 1.1

## Knowledge Gaps
- **55 isolated node(s):** `github.com/AwesomeDadNO/AuraSystem/AuraCore/cmd/auracore-guard`, `github.com/AwesomeDadNO/AuraSystem/AuraCore`, `-openDashboard`, `AppKit`, `Foundation` (+50 more)
  These have ≤1 connection - possible missing edges or undocumented components. (Counts symbols only; 312 node(s) total have ≤1 connection when file, concept and rationale nodes are included.)
- **11 thin communities (<3 nodes) omitted from report** — run `graphify query` to explore isolated nodes.

## Suggested Questions
_Questions this graph is uniquely positioned to answer:_

- **Why does `Server` connect `Web · Server` to `go_pkg_strings`, `Web · writeErr()`, `Home · newService()`, `Energy · Service`, `Home · Service`, `Jarvis · Supervisor`, `Amc · Service`, `Web · .Handler()`, `Matter · Helper`, `Web · .linkClaim()`, `Web · .backupDownload()`, `Liveguard · DeviceHTTPS`, `Automate · automate_test.go`, `Config · Store`, `Web · dnsModule`, `Web · mediaView`, `Web · .tailnetJoin()`, `Auracore · run()`, `Media · Service`, `Web · securityServer()`, `Remote · Hub`, `Core · Kernel`, `Database · DB`, `Web · .mediaView()`, `Network · TailscaleNode`, `Dnsfilter · Filter`, `sync.Mutex`, `Info · Service`, `Auraconnect · Hub`, `Core · .Run()`, `Auraconnect · AllowsProfile()`, `Home · Device`, `Web · .nestCallback()`?**
  _High betweenness centrality (0.099) - this node is a cross-community bridge._
- **What connects `github.com/AwesomeDadNO/AuraSystem/AuraCore/cmd/auracore-guard`, `github.com/AwesomeDadNO/AuraSystem/AuraCore`, `-openDashboard` to the rest of the system?**
  _55 weakly-connected nodes found - possible documentation gaps or missing edges._
- **Should `go_pkg_strings` be split into smaller, more focused modules?**
  _Cohesion score 0.05271012940494794 - nodes in this community are weakly interconnected._
- **Why does `Service` connect `Home · Service` to `go_pkg_strings`, `Web · writeErr()`, `Home · SonosLanBridge`, `Energy · Service`, `Home · castConn`, `Network · DeviceKeys`, `Web · Server`, `Home · mqttClient`, `Home · Snapshot`, `Matter · Helper`, `Config · Store`, `Home · .dirigeraCall()`, `Home · encodeTuyaLANPacket()`, `Web · .nestCallback()`, `sync.Mutex`?**
  _High betweenness centrality (0.031) - this node is a cross-community bridge._
- **Should `Ui · app.js` be split into smaller, more focused modules?**
  _Cohesion score 0.07030978071702054 - nodes in this community are weakly interconnected._
- **Why does `Filter` connect `Dnsfilter · Filter` to `go_pkg_strings`, `Web · writeErr()`, `Energy · Service`, `Dnsfilter · lists.go`, `Matter · Helper`, `Dnsfilter · upstreams`, `Dnsfilter · clients`, `Dnsfilter · .Resolve()`, `Dnsfilter · msg.go`, `Dnsfilter · stats.go`, `sync.Mutex`?**
  _High betweenness centrality (0.031) - this node is a cross-community bridge._
- **Should `Web · writeErr()` be split into smaller, more focused modules?**
  _Cohesion score 0.06374193548387097 - nodes in this community are weakly interconnected._
Community labels use the dominant source folder and a highly connected node.

Graph health check found 7 self-loop edges and 70 relationships sharing endpoint pairs that collapse in the default undirected graph. No missing or dangling endpoints were found.
