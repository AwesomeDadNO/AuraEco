# AMC library API

How an Aura app reads and plays the music on AMC. The app must first be paired (see [pairing.md](pairing.md)); every request below uses that device token.

- **Base URL:** `http://<ip>:<port>`, from discovery or `server` in the pair response.
- **Auth:** `Authorization: Bearer amc_…` on every JSON request. `401 {"error":"unpaired"}` means the device was removed; pair again.
- **IDs:** opaque, stable strings. They stay the same across rescans as long as the file stays in the same place, so they are safe to store in playlists and favourites.
- **Relative URLs:** `stream_url`, `cover_url` and `image_url` are relative. Prefix them with the base URL.

To find and download music that is not on the server yet, see [download-api.md](download-api.md). Start with [app-integration.md](app-integration.md) for the whole flow.

## What AMC serves

AMC scans the two folders set on the admin page ("Musikkbibliotek" and "Lagringsmappe"):

- at start;
- within a minute of files being added, removed or renamed;
- right after a download finishes;
- every 6 hours;
- when the folders are changed;
- when "Skann nå" is pressed.

Apps hear about changes on the live stream (see [app-integration.md](app-integration.md)).

- **Formats:** FLAC, MP3, M4A/ALAC, OGG, Opus, WAV and AAC.
- **Tags:** read from the files. Where tags are missing, AMC falls back to `Artist/Album/01 - Title.ext` from the folder and file names.
- **Albums:** grouped by album artist + album title.
- **Covers:** the picture embedded in the files, otherwise `cover.jpg`, `folder.jpg` or `front.jpg` in the album folder.

## Endpoints

| Request | Returns |
|---|---|
| `GET /api/library` | `{version, artists, albums, tracks, scanned_at, scanning}` |
| `GET /api/library/artists?offset&limit` | Page of artists, A–Z |
| `GET /api/library/artists/{id}` | `{artist, albums}`; albums are oldest first |
| `GET /api/library/albums?offset&limit&sort=name\|recent\|year` | Page of albums. `name` = by artist then year (default), `recent` = newest added first, `year` = newest release first |
| `GET /api/library/albums/{id}` | `{album, tracks}`; tracks are in disc/track order |
| `GET /api/library/tracks?offset&limit` | Page of all tracks (artist → album → track) |
| `GET /api/library/tracks/{id}` | One track |
| `GET /api/library/search?q=…&limit=20` | `{artists, albums, tracks}`. Every word must match. Ignores case and accents (`bjork` finds Björk). Exact and prefix matches come first. |
| `GET /api/library/cover/{album_id}?size=512` | JPEG cover. `size`: 128, 256, 512 (default), 1024, or 0 for the original file |
| `GET /api/library/stream/{track_id}` | The audio file as is, with `Range` support for seeking |

**Paging:** `offset` defaults to 0, `limit` to 100 (max 500). A page looks like `{"items": [...], "total": 1234, "offset": 0, "limit": 100, "version": "…"}`.

**Caching:** JSON responses carry an `ETag`. Send it back as `If-None-Match` and you get `304 Not Modified` while nothing has changed. `version` in `GET /api/library` changes whenever any track is added, removed or edited. Check it at start and refresh cached lists only when it differs.

## Objects

**Track**

```json
{
  "id": "9f2c…", "title": "Hurricane", "artist": "Kanye West", "album_artist": "Kanye West",
  "album": "Donda", "genre": "Hip-Hop", "year": 2021, "track_no": 2, "disc_no": 1,
  "duration_ms": 243000, "format": "flac", "size": 31457280,
  "album_id": "a81e…", "artist_id": "3c0d…", "added_at": "2026-11-20T10:00:00Z",
  "stream_url": "/api/library/stream/9f2c…?d=…&e=…&s=…",
  "cover_url": "/api/library/cover/a81e…?d=…&e=…&s=…"
}
```

**Album:** `id, title, artist, artist_id, year, genre, track_count, duration_ms, added_at, has_cover, cover_url`

**Artist:** `id, name, album_count, track_count, image_url` (the cover of the artist's newest album)

Fields that are empty or zero may be left out: `genre`, `year`, `track_no`, `disc_no`, and `cover_url` when there is no cover. `duration_ms` is 0 when the length could not be read; AAC files never have one. In that case, take the length from the player.

## Playing and showing covers

`stream_url` and `cover_url` are **signed**: they work without the `Authorization` header, so they can be handed straight to ExoPlayer/Media3, Coil, Chromecast or the TV.

- **Expiry:** a signed URL works for about a day and is tied to this device. Removing the device on the admin page stops its URLs at once. For a long-lived queue, fetch the track again (`GET /api/library/tracks/{id}`) to get a fresh URL.
- **Cover size:** add `&size=256` to `cover_url` to pick a size. The signature does not cover `size`.
- **Without the signature:** `/api/library/stream/{id}` and `/api/library/cover/{id}` also accept the Bearer header instead.

Streams are the original files, with no transcoding. A FLAC over the home network is fine. Over mobile data it can be large.

## Mapping to AuraAmp's `Track` (`ui/model/Models.kt`)

| AuraAmp `Track` | AMC |
|---|---|
| `id` | `"amc:" + id`, so it never clashes with Deezer ids |
| `title`, `artist`, `album` | `title`, `artist`, `album` |
| `coverUrl` | `base + cover_url + "&size=512"` (or `""`) |
| `streamUrl` | `base + stream_url` |
| `origin` | `"amc"` |
| `durationSeconds` | `duration_ms / 1000` |

Albums map to `Track(isAlbum = true, id = "amc:" + album.id, coverUrl = …)`, or to a `Playlist` row, the same way the app shows Deezer albums.

Suggested flow in the app:

1. At start, `GET /api/library`. If `version` changed, refresh cached lists.
2. Library tab: `GET /api/library/albums?sort=recent`, artists from `/artists`, album detail from `/albums/{id}`.
3. Search: call `/api/library/search` alongside Deezer and show AMC hits as "På serveren".
4. Play: give `base + stream_url` to the player.

## Quick test with curl

```bash
BASE=http://192.168.1.10:8484
TOKEN=amc_…   # from POST /api/link/claim
curl -H "Authorization: Bearer $TOKEN" "$BASE/api/library"
curl -H "Authorization: Bearer $TOKEN" "$BASE/api/library/albums?sort=recent&limit=5"
curl -H "Authorization: Bearer $TOKEN" "$BASE/api/library/search?q=donda"
```
