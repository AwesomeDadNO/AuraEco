# Sports, Library and AMC Search Design

## Intent

Make the content shell unambiguous: one watchlist, separate movie and TV catalogues, a compact home sports widget beside Continue Watching, and AuraAmp search that treats AuraMusic Companion as a first-class searchable/downloadable source.

## Constraints

- Do not install the build on an emulator, TV, phone, or any other device.
- Keep the Sportmonks token out of committed source. A local development token may be supplied through `local.properties`, migrated once into encrypted app storage, and omitted from release builds.
- Movies always browse `MediaType.MOVIE`; TV always browses `MediaType.TV`. Neither page may expose a media-type switch.
- Keep `Min liste` as the only watchlist destination. Remove the extra bookmark/Watch Later destination while preserving Likes.
- Remove the focused-card hero shelf from Home. Continue Watching and the favourite-team sports widget share one horizontal section, with sport on the right when configured.
- AMC search uses `GET /api/music/search`; status uses `GET /api/music/status`; downloads use the documented POST/GET endpoints; server changes arrive through `GET /api/events` SSE.
- Never expose AMC device tokens or Sportmonks credentials in logs or UI.

## Approach

Use the existing Compose shell and repositories rather than adding a second navigation or data layer. `VideoLibrary` receives a fixed media type from its destination. Home gets one two-column composable. `AmcConnection` becomes the state owner for AMC capability, combined search results and downloads, while a small SSE client invalidates/refetches state on server events.

For Sportmonks, use a debug-only local property as a one-time bootstrap into Android Keystore. This restores the test workflow without committing the key or making release APKs depend on it. The Settings field remains the production path.

## Non-goals

- No application installation in this task.
- No AMC server changes; the server API is already implemented and documented.
- No second watchlist migration; existing `Min liste` data remains unchanged.

## Success

- Sports search distinguishes missing credentials, API failure and empty results.
- Movie/TV pages cannot cross media types.
- Menu contains one watchlist destination.
- Home has no expanding TMDB shelf and places sport beside Continue Watching.
- AuraAmp can search server library plus downloadable albums/songs, gate download buttons by status, show progress, and react to SSE events.

