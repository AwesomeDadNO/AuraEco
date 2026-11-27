# AMC search and download API

How an Aura app finds music that is not on the server yet and asks AMC to download it. The app must be paired first (see [pairing.md](pairing.md)). Every request uses the device token: `Authorization: Bearer amc_…`.

## How it works

1. **Find an album** with MusicBrainz: `GET /api/music/discover`. This search is free and needs no setup.
2. **Ask for it** with `POST /api/music/downloads`. AMC then:
   - searches for the album and picks the best torrent (lossless before lossy, enough seeders, no discographies);
   - sends it to the debrid service (Torbox or Real-Debrid);
   - waits until the service has the files;
   - downloads the music, covers and cue/log files into the download folder;
   - rescans the library.
3. **Follow the job** on the live stream (`GET /api/events`, see [app-integration.md](app-integration.md)) or with `GET /api/music/downloads` until its `state` is `done`. The album then shows up in `/api/library` like any other.

To pick a torrent yourself, search with `GET /api/music/sources` and send its `source_id` instead.

Where AMC searches ("Søkekilder" on the admin page):

- **Knaben** is built in and on by default. It is a public search service (knaben.org) that covers many torrent sites, and it needs no setup. The search text is sent to it.
- **Prowlarr** is optional, for those who want to pick their own indexers: its address and API key, with at least one indexer added in Prowlarr itself.
- When both are on, AMC searches both at once and merges the hits, keeping one per torrent.

What the admin sets up first, on the admin page:

- a debrid service that can download (Torbox or Real-Debrid);
- a download folder ("Lagringsmappe").

Check `GET /api/music/status` to know what to show in the app.

## Endpoints

| Request | Returns |
|---|---|
| `GET /api/music/status` | `{discover, sources, search_sources, download, service, can_download}` (see below) |
| `GET /api/music/search?q=…` | Library hits plus MusicBrainz `albums` and `songs` in one call (see [app-integration.md](app-integration.md)) |
| `GET /api/music/discover?q=…` | `{albums: [Album]}`, up to 20 MusicBrainz albums |
| `GET /api/music/sources?q=…` | `{items: [Source]}`, up to 50 torrents, most seeders first. Can take up to a minute. |
| `POST /api/music/downloads` | `202 {download: Download, existing: false}`, or `200 {…, existing: true}` when the same thing is already queued |
| `GET /api/music/downloads` | `{items: [Download]}`: every job on the server, newest first |
| `GET /api/music/downloads/{id}` | One `Download` |
| `DELETE /api/music/downloads/{id}` | Cancels the job if it is running, or removes it from the list if it has finished. Only for the device that started it. |

### What `GET /api/music/status` tells the app

| Field | Meaning in the app |
|---|---|
| `discover` | Album search works (MusicBrainz is switched on). |
| `sources` | Torrent search works: at least one search source is on. |
| `search_sources` | The sources in use, e.g. `["Knaben"]` or `["Knaben", "Prowlarr"]`. |
| `download` | Downloads can run: a debrid service, a search source and a download folder are all set. |
| `service` | The debrid service name, e.g. "Torbox". |
| `can_download` | This device is allowed to start downloads. The admin can switch it off per device. |

### Request body for `POST /api/music/downloads`

Send one of these:

```json
{"release_id": "0d6a5a2c-…"}
{"artist": "Sleep Token", "album": "Even in Arcadia"}
{"source_id": "src_93437e502d38963c4d70"}
```

- **`release_id`** is the `id` of an album from `/discover`. AMC looks up the artist and title itself.
- **`artist` + `album`** is the same thing as plain text. `release_id` may be sent along with them.
- **`source_id`** is the `id` of a hit from `/sources`. It is valid for 6 hours.

### Errors

| Response | Meaning |
|---|---|
| `409 {"status":"unavailable","error":…}` | The admin has not set up what this needs. `error` says what is missing. |
| `403 {"error":"not_allowed"}` | This device may not download. |
| `429 {"error":"too_many"}` | The device already has 5 active downloads. |
| `400 {"error":…}` | Bad request, e.g. a `source_id` that has expired. |

## Objects

**Album** (`/discover`)

```json
{"id": "0d6a5a2c-…", "title": "Even in Arcadia", "artist": "Sleep Token", "year": "2025", "type": "Album",
 "cover_url": "https://coverartarchive.org/release-group/…/front-250",
 "in_library": "a81e…"}
```

`in_library` is the AMC album id when the album is already on the server. In that case, open it with `/api/library/albums/{id}` instead of offering a download. The field is missing when the album is not on the server.

**Source** (`/sources`)

```json
{"id": "kn_…", "title": "Sleep Token - Even in Arcadia (2025) [FLAC]", "indexer": "The Pirate Bay", "source": "Knaben",
 "size": 412000000, "seeders": 40, "leechers": 2, "format": "FLAC", "published_at": "2025-05-09T00:00:00Z"}
```

`indexer` is the site the torrent was found on. `source` is the search service: `Knaben` or `Prowlarr`.

`format` is guessed from the title: `FLAC`, `FLAC 24-bit`, `MP3 320`, `MP3 V0`, `MP3`, `AAC`, `Opus`, or missing.

**Download**

```json
{"id": "dl_…", "title": "Sleep Token - Even in Arcadia (2025) [FLAC]", "artist": "Sleep Token", "album": "Even in Arcadia",
 "state": "remote", "status": "Torbox henter (42 %)", "progress": 0.42,
 "format": "FLAC", "size": 412000000, "service": "torbox",
 "files": 0, "files_done": 0, "bytes_total": 0, "bytes_done": 0,
 "requested_by": "Pixel 9", "album_ids": ["a81e…"], "mine": true, "error": "", "folder": "",
 "created_at": "…", "updated_at": "…", "finished_at": null}
```

**States**, in order:

| `state` | What is happening |
|---|---|
| `queued` | Waiting for a free slot. Two jobs run at once. |
| `searching` | Looking for a torrent (Knaben, Prowlarr). |
| `adding` | Sending the torrent to the debrid service. |
| `remote` | The service is fetching the torrent. `progress` is its progress. Cached torrents skip this in seconds. |
| `downloading` | AMC is copying the files. `progress`, `files_done`/`files` and `bytes_done`/`bytes_total` move. |
| `done` | The files are in `folder`, inside the download folder, and a library rescan has started. Once the rescan is done, `album_ids` lists the library albums the job became. |
| `failed` | `error` says why, in Norwegian. The admin can retry it. |
| `cancelled` | Stopped. |

- **`progress`** goes from 0 to 1 within the current state.
- **`status`** is a short Norwegian text you can show as it is.
- **Polling:** every 2–5 seconds while a job is active is fine.

## Suggested flow in AuraAmp

1. At start, call `GET /api/music/status`. Show a "Last ned til serveren" button only when both `download` and `can_download` are true.
2. Search: call `/api/library/search` (already on the server) and `/api/music/discover` (everything else) at the same time.
   - Show discover hits with `in_library` as "På serveren".
   - Show the rest with a download button.
3. When the user taps download, send `POST /api/music/downloads {"release_id": album.id}`, then show the job in a "Nedlastinger" list.
4. When the job reaches `done`, refresh the library. `version` in `GET /api/library` changes once the rescan has finished.
5. Optionally, offer "Velg kilde selv" with `/api/music/sources` for power users.

## Admin page API

The admin page (cookie login) uses the same queue. These endpoints are also handy for scripts on the same machine:

| Request | What it does |
|---|---|
| `GET /api/admin/sources?q=…` | Searches the same way as `/api/music/sources`. |
| `GET /api/admin/downloads` | Returns `{items, discover, sources, download, service}`. |
| `POST /api/admin/downloads` | Starts a download. Takes the same body as `/api/music/downloads`, plus `{"magnet": "magnet:?…"}`. |
| `POST /api/admin/downloads/{id}/cancel` | Cancels a job. |
| `POST /api/admin/downloads/{id}/retry` | Runs a failed or cancelled job again. |
| `POST /api/admin/downloads/{id}/remove` | Removes a job from the list. |
| `POST /api/admin/downloads/clear` | Removes every finished job from the list. |
| `POST /api/indexer/test` | Checks the Prowlarr address and key. |
| `PUT /api/settings` | `indexer: {knaben, enabled, url, api_key}` switches Knaben and Prowlarr on or off. |
| `POST /api/devices/{id}/downloads` | Takes `{"can_download": bool}` and allows or blocks downloads for one device. |

The queue is saved in `downloads.json` next to the config. A job that was running when AMC stopped continues after a restart. Files that are already complete are not downloaded again.

## Quick test with curl

```bash
BASE=http://192.168.1.10:8484
TOKEN=amc_…
curl -H "Authorization: Bearer $TOKEN" "$BASE/api/music/status"
curl -H "Authorization: Bearer $TOKEN" "$BASE/api/music/discover?q=sleep+token+arcadia"
curl -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
     -d '{"release_id":"<id from discover>"}' "$BASE/api/music/downloads"
curl -H "Authorization: Bearer $TOKEN" "$BASE/api/music/downloads"
```
