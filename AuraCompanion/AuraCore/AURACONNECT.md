# AuraConnect: one protocol for every Aura device and AuraCore

Agreed with the owner 2026-12-02. AuraSync, AuraPlay (and the older AuraRemote), AuraCore's maintenance and
backup calls, AuraHome and the media library were separate protocols that each did the same three things in
their own way: find out who you are talking to, ask it to do something, and hear about changes. AuraConnect now
does those three things once. Sync, play, backup, home, media and music are **channels** on top of it.

The same model is used between devices (phone ↔ TV, over AuraConnect's own encrypted link, port 47131, in
`AuraConnect/core`) and between a device and AuraCore (over HTTPS, below). An app writes one handler for
`play.state` whether the state comes from a TV directly or through AuraCore.

## The model

Everything is an **operation**: a dotted name (`playback.pause`, `sync.pull`, `backup.now`) with arguments,
answered with a result.

```json
// call
{ "op": "playback.pause", "args": { "device": "tv-stue" } }
// result
{ "ok": true, "data": { … } }
{ "ok": false, "error": "NOT_ALLOWED", "message": "This device may not control playback." }
```

`error` is one of AuraConnect's `CallError` values: `UNREACHABLE`, `NOT_PAIRED`, `NOT_ALLOWED`,
`UNKNOWN_OPERATION`, `BAD_REQUEST`, `DENIED`, `TIMEOUT`, `FAILED`, and `UNAVAILABLE` (the module that serves the
operation is switched off on AuraCore).

A **push** (something that happened) is an operation the other side calls on you: `play.state` carries a
receiver's state, `sync.event` a change to a profile's library. Between devices it arrives as a call; from
AuraCore it arrives on the event stream. Either way the app handles it with the handler registered for that op.

Operations are checked against **permissions**, the same names on both sides:

| Permission | Allows | AuraCore grants it to |
|---|---|---|
| `PLAYBACK_STATUS` | seeing what plays | every paired device |
| `PLAYBACK_CONTROL`, `QUEUE_EDIT` | controlling another device | devices allowed to control (`can_remote`) |
| `PLAYLIST_SYNC`, `WATCHLIST_SYNC`, `USER_SYNC` | the profile's library, progress, likes | every paired device |
| `HOME_CONTROL` | AuraHome: lights, scenes, the doorbell | devices allowed to control (`can_remote`) |
| `MEDIA_STREAM` | playing films and music from AuraCore | devices allowed to stream (`can_stream`) |
| `MEDIA_DOWNLOAD` | keeping music on the device | devices allowed to download (`can_download`) |
| `CORE_MAINTAIN` | backups and restarting AuraCore | devices allowed to look after it (`can_maintain`) |
| `MEDIA_SEND`, `CREDENTIAL_RECEIVE` | device to device only | — |

## AuraConnect on AuraCore (HTTPS)

Pairing is unchanged: `GET /api/v1/link/info` and `POST /api/v1/link/claim` give the device its token and
AuraCore's key pin. After that, three addresses carry everything, all with `Authorization: Bearer <token>`
(the admin page uses its login instead):

| | |
|---|---|
| `GET /api/v1/connect` | **Hello.** Who AuraCore is, the protocol version, which channels are on (with their versions), this device's permissions and the operations it may call. |
| `POST /api/v1/connect/call` | **Call** one operation: `{op, args}` → result as above. Always answers 200 with `ok` true or false, except when the device is not paired (401). |
| `GET /api/v1/connect/events` | **Pushes**, as server-sent events: every message is `event: call` with `{op, args}` as data. `?channels=play,sync` picks channels; it opens with `event: hello`. |

The protocol version is `1`; a channel's version goes up when its operations change.

### Operations on AuraCore (version 1)

| Channel | Operation | Arguments | Permission |
|---|---|---|---|
| link | `link.me` | — | any |
| | `devices.list` | — | any: the household's other devices, with tailnet addresses and AuraConnect's port |
| sync | `sync.state` | — | `USER_SYNC` |
| | `sync.pull` | `since`, `limit` | `USER_SYNC` |
| | `sync.push` | `events` | `USER_SYNC` |
| | `sync.continue` | — | `WATCHLIST_SYNC` |
| | `sync.progress.set` | `media_id`, `status`, `position_ms`, `duration_ms` | `WATCHLIST_SYNC` |
| | `sync.progress.remove` | `mediaId` | `WATCHLIST_SYNC` |
| | `sync.watchlist.get` / `.set` / `.remove` | `mediaId` for remove | `WATCHLIST_SYNC` |
| | `sync.likes.get` / `.set` / `.remove` | `entity_id`, `entity_type` | `USER_SYNC` |
| | `sync.playlists.get` / `.create` / `.remove` | `id` for remove | `PLAYLIST_SYNC` |
| | `sync.playlists.items` / `.items.add` / `.items.remove` | `id`, `itemId` | `PLAYLIST_SYNC` |
| photos | `photos.list` | `since` (added after, ms), `limit`, `kind` (photo, screenshot, document, video), `keep` (1) | `USER_SYNC` |
| | `photos.sorted` | — | `USER_SYNC` |
| | `photos.remove` | `id` | `USER_SYNC` |
| play | `play.state` | this device's state (it is playing) | `PLAYBACK_STATUS` |
| | `playback.play` / `.pause` / `.seek` / `.next` / `.handoff` | `device` (the target), `position_ms`, `media_id` … | `PLAYBACK_CONTROL` |
| backup | `backup.status`, `backup.errors` | — | `CORE_MAINTAIN` |
| | `backup.now` | — | `CORE_MAINTAIN` |
| | `core.restart` | — | `CORE_MAINTAIN` |
| home | `home.get`, `home.action` | `id`, `action`, `value` … | `HOME_CONTROL` |
| media | `media.home`, `media.movies`, `media.movie`, `media.shows`, `media.show`, `media.search` | `id`, `q` | `MEDIA_STREAM` |
| music | `music.artists`, `music.albums`, `music.tracks`, `music.search`, `music.status` | `q` | `MEDIA_STREAM` |

Pushes on the event stream:

| Op | When | Args |
|---|---|---|
| `play.state` | a device AuraCore knows about changed what it plays | its state |
| `playback.*` | another device asks this one to pause, seek … | `from` (the sender), and the command's arguments |
| `sync.event` | the profile's library, progress, likes or playlists changed | the sync event |
| `home.event` | the doorbell rang, a person or motion was seen | the home event |

### Profiles

Library, watchlist, playlists, likes, progress and photos belong to a profile. A device that names no profile (AuraAmp
on a phone) uses the main profile, `p_admin`, the same one AuraBox's main profile uses; `default` and `main` are
older names for it. When AuraCore starts, anything still stored under those names is moved into `p_admin`, the newer
copy winning where both have the same item.

### Photo backup

Each profile's photos and videos from its phones and tablets are kept on AuraCore, encrypted by AuraGuard
(each file, its thumbnail and the profile's index are bound to the profile, so they cannot be moved to another).
A photo's id is the hex SHA-256 of its bytes, so the same picture from two phones is kept once.

| | |
|---|---|
| `POST /api/v1/photos` | the photo or video as the body; `Content-Type`, `X-Aura-Photo-Id`, optional `X-Aura-Taken-At` (ms) and `X-Aura-Name`. 201 when kept, 200 with `existing: true` when it already was. Up to 64 MB. |
| `GET /api/v1/photos/{id}` | the file (byte ranges work, for videos) |
| `GET` / `PUT /api/v1/photos/{id}/thumb` | a small JPEG; AuraCore makes it for JPEG, PNG and GIF, the phone sends its own for HEIC and video |
| `DELETE /api/v1/photos/{id}` | removes it |
| `GET /api/v1/photos/sorted` | counts per kind, how many are not sorted yet, and the groups of nearly the same pictures (`ids`, `keep`: the one to keep, `bytes`: what removing the others frees) |

**Sorting.** AuraCore sorts every photo when it arrives (and the ones kept before, in the background): `kind` is
`photo`, `screenshot`, `document` (a photographed or scanned sheet of paper) or `video`; `text` marks a screenshot
with text in it (a conversation, a receipt) as opposed to a screenshot of a picture; `keep` marks what is likely
worth keeping (documents and screenshots with text). `similar` on a photo in `GET /api/v1/photos` is the best photo
of its group of nearly the same pictures (a burst, the same picture saved twice). The rules look at the picture,
its name and its EXIF camera tags, on AuraCore only; they can be wrong, so apps should show them as suggestions.
A HEIC photo is sorted from the thumbnail the phone sends, so send it.

Photos are not in AuraCore's own settings backup (they would make it huge); they are the backup of the phone.

### Films and series on the TV (device to device)

`video.play` (permission `PLAYBACK_CONTROL`) asks AuraBox on a TV to play a title: `titleKey`
(`tmdb:movie:<id>` or `tmdb:tv:<id>`), `title`, `season` and `episode` together for an episode, and `positionMs`.
Only what the title is travels, never a link or a token: the TV finds its own best source, as when the title is
picked on the TV, so the TV profile's age rules still apply. Anything else answers `BAD_REQUEST`.

### Reaching devices away from home

`devices.list` gives each paired device's tailnet addresses when the built-in Tailscale is set up. Apps try the
local address first and the tailnet addresses after it, on AuraConnect's port, so AuraPlay and the remote also
work over Tailscale.

Films, pictures and music themselves are still fetched from their own addresses (`/api/v1/media/stream/…`,
`/api/library/stream/…`): they are files, not operations, and players need plain URLs.

## The old addresses

`/api/v1/sync/*`, `/api/v1/remote/*`, `/api/v1/link/maintenance*` and the rest keep working, so apps that are
not updated yet still sync and play. They are now one way in among two; new features are added as operations
only. When AuraAmp and AuraBox both speak AuraConnect to AuraCore, the old addresses are removed.

## In the apps (next)

`AuraConnect/core` gets an `AuraCoreLink`: hello, call and the event stream above, with the pin and token the
pairing already stores. It feeds pushes into the same command handlers as device-to-device calls, so AuraPlay,
sync and home work the same whether AuraCore is there or not.

- **AuraAmp (phone):** `AuraSyncManager` and `AmcManager` move to `sync.*` and `music.*`; the remote control
  moves to `playback.*` with `play.state` pushes.
- **AuraBox (desktop, TV, tablet, iPad):** `corelink/AuraCoreClient` moves to the same link; the TV publishes
  `play.state` and answers `playback.*`; backup and restart in its settings use `backup.*`.
