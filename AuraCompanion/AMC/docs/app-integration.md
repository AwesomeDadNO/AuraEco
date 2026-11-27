# Integrating AuraAmp with AMC

This is the guide to start from when building AMC support into AuraAmp or AuraOS. It ties the other documents together:

- [pairing.md](pairing.md): finding the server and pairing with a 6-digit code.
- [library-api.md](library-api.md): listing and playing what is on the server.
- [download-api.md](download-api.md): asking the server to download music.

Every request below carries the device token: `Authorization: Bearer amc_…`.

JSON answers are gzipped when the request has `Accept-Encoding: gzip`. OkHttp does this by itself, so a 500-track list arrives as about 12 KB instead of 70 KB. Audio, covers and `/api/events` are never gzipped.

## The whole flow

1. **Find and pair.** Discovery (UDP 47132) finds the server. The user types the 6-digit code, and the app stores `token` and the server address.
2. **Open the live stream:** `GET /api/events`. It stays open, and the server pushes changes to the app, so the app does not have to poll.
3. **Load the library:** `/api/library/albums`, `/artists` and so on. Cache the result under the library `version`.
4. **Search** with one call: `GET /api/music/search?q=…`. The answer has three parts:
   - `library` holds what is already on the server and can be played now;
   - `albums` and `songs` come from MusicBrainz and can be downloaded;
   - hits that are already on the server carry `in_library`, so show them as "På serveren".
5. **Download:** `POST /api/music/downloads {"release_id": …}`. The server then does everything by itself:
   - finds a torrent;
   - sends it to Torbox or Real-Debrid;
   - downloads the files into the download folder;
   - scans the library.
6. **Follow the job on the stream.** `download` events show the progress. When the job is `done`, a `library` event follows and the download event carries `album_ids`, so the app can open the new album straight away.

## The live stream: `GET /api/events`

This is a [Server-Sent Events](https://html.spec.whatwg.org/multipage/server-sent-events.html) stream (`text/event-stream`). On Android, OkHttp's `okhttp-sse` (`EventSources.createFactory(client)`) reads it. Set no read timeout on that client, or one longer than 60 s.

```
event: hello
data: {"server":{…},"music":{"download":true,…},"library":{"version":"…","tracks":1234,…},"downloads":[…]}

event: library
data: {"version":"9f2c…","artists":120,"albums":340,"tracks":4100,"scanned_at":"…"}

event: download
data: {"id":"dl_…","state":"downloading","progress":0.4,"status":"Laster ned til serveren",…,"mine":true}

event: download
data: {"id":"dl_…","state":"done","album_ids":["a81e…"],…}

event: download
data: {"id":"dl_…","state":"removed"}

: ping
```

| Event | When | What to do |
|---|---|---|
| `hello` | First, on every (re)connect | Compare `library.version` with your cache and refresh if it differs. Show the downloads in `downloads`. |
| `library` | After a scan that changed the library | Refresh cached lists. Use `ETag`/`If-None-Match` to keep it cheap. |
| `download` | Whenever a job changes, from any device. During copying, at most about once a second per job. | Update the job's row. `mine` tells whether this device started it. |
| `: ping` | Every 25 s | Nothing. It only keeps the connection open through routers. |

- **Reconnecting:** the stream ends when the app goes to the background, when the network drops, or when the server restarts. Reconnect with a short back-off: the stream asks for 5 s (`retry: 5000`). Each new connection starts with a fresh `hello`, so nothing is lost.
- **Unpaired device:** a `401` means the device was removed. In that case, stop and pair again.
- **Admin page:** while a stream is open, the device is shown there as "tilkoblet nå".

## Search: `GET /api/music/search?q=…&types=albums,songs`

```json
{
  "library": {"artists": [Artist], "albums": [Album], "tracks": [Track]},
  "albums": [{"id": "<release group id>", "title": "Even in Arcadia", "artist": "Sleep Token", "year": "2025",
              "type": "Album", "cover_url": "https://coverartarchive.org/…", "in_library": "<AMC album id, if present>"}],
  "songs":  [{"id": "<recording id>", "title": "Look to Windward", "artist": "Sleep Token", "duration_ms": 464000,
              "album": "Even in Arcadia", "release_id": "<release group id>", "year": "2025",
              "cover_url": "…", "in_library": "<AMC track id, if present>"}],
  "error": "only set when MusicBrainz failed; library results are still there"
}
```

- **`library`** uses the same objects as [library-api.md](library-api.md), with signed `stream_url` and `cover_url`. These play right away.
- **Downloading:** a song is downloaded as **its whole album**: send `{"release_id": song.release_id}`. AMC picks the studio album the song is on rather than a single or a compilation.
- **Searching while typing:** wait about 400 ms after the last key press before searching, cancel the previous request, and use a read timeout of at least 20 s.
  - A newer search from the same device replaces an older one that is still running. The older one answers at once with only the library hits and `"superseded": true`; ignore that answer.
  - Results are cached for 10 minutes, so repeating a search is instant.
- **`in_library`:** on `albums` it is an AMC **album** id (`/api/library/albums/{id}`). On `songs` it is an AMC **track** id (`/api/library/tracks/{id}`).
- **Speed:** MusicBrainz allows one lookup per second, so `albums` and `songs` each add about a second.
  - Pass `types=albums` or `types=songs` when only one is needed.
  - Or call `/api/library/search` first for an instant answer, then this endpoint for the rest.

## How quickly new music shows up

- **Checks:** AMC checks the music folders for new, removed or renamed files **every minute**. This is cheap: it only checks the modification time of each folder and does not read any files. It scans only when something has changed, and then only reads the new or changed files.
- **Downloads made by AMC** are scanned as soon as they finish.
- **Full scan:** every 6 hours AMC reads everything again. This catches tags edited in place, which do not change the folder. The admin can also press "Skann nå".
- **Notification:** the app hears about every change through the `library` event, usually within a minute of a file landing in the folder.
