# AMC and Entertainment Shell Design

## Intent

AuraOS remains content-first: movies, series, music and live sport are first-class destinations while service apps remain playback providers. AuraMusic Companion (AMC) becomes AuraAmp's local music server and acquisition companion rather than another visible app silo.

## Navigation and home

- The left rail is always ordered: Home, Popular & New (flame), TV Shows, Movies, My List (+), then Library entries Likes, Watch Later and Media Server. Profile and Settings stay at the bottom.
- Search remains in the top bar and is not duplicated in the rail.
- Home's leading TMDB area uses the supplied Continue Watching composition: the focused title expands into a large information card; neighboring titles stay compact and grow only when focused.
- Rows use real TMDB content. No demo sports or film data is shown when a source is unavailable.

## Playback controls

- Video and music use the supplied compact floating control strip: artwork and title on the left, transport controls in the center, elapsed/remaining time and volume on the right.
- The control strip is D-pad reachable, has deterministic return focus, and does not move the hero vertically when focus moves horizontally.
- AuraAmp retains its full-screen waveform/progress presentation, queue and screensaver, but transport styling is shared with video.

## AuraMusic Companion

- Settings > Connections > AuraConnect gains `AuraMusic Companion (AMC)`.
- AuraOS discovers AMC through the existing AuraConnect UDP discovery convention (`SERVER` type), permits manual address entry, validates `/api/link/info`, and pairs with the existing six-digit AMC code.
- The issued device token is stored through Android encrypted preferences and is never logged.
- A paired TV can browse and search AMC's indexed local library, stream a track with HTTP range support, search MusicBrainz-backed discovery results, and request a server-side download.
- “Download” means AMC stores the file in its configured music library. The TV does not keep a second local copy.
- Download requests expose queued/running/complete/failed state. A discovery result with no configured acquisition provider remains playable only when it already exists locally and clearly reports that download is unavailable.

## Security and reliability

- Sportmonks and AMC credentials must never be compiled into an APK or written to logs.
- Device APIs require a valid AMC bearer token except public server info and pairing claim.
- Library paths are opaque IDs; clients never send arbitrary filesystem paths.
- Pagination, transient failures and token replacement must not permanently poison caches.

## Approach

Use the existing AMC pairing/discovery work and extend it with a small authenticated device music API, then add a dedicated Android client/repository that maps server tracks into AuraAmp's existing `AmpTrack` model. This avoids duplicating AuraConnect's TV/phone command protocol while preserving its discovery and pairing experience. The alternative—embedding a full shared JVM AuraConnect server protocol into Go—adds encryption and compatibility work without improving the user flow.

## Verification

- Go unit/integration tests cover pairing authorization, indexing, search, range streaming and download state.
- Kotlin unit tests cover discovery parsing, credential persistence boundaries and server-to-`AmpTrack` mapping.
- A 1920×1080 Android TV emulator verifies D-pad navigation, settings pairing, library/search rendering and both player strips. No physical TV installation is performed.
