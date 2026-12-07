# AuraCore Server API Documentation (`API.md`)

This is the developer reference for **AuraCore** server API endpoints.

---

## Base URLs
- Local LAN: `http://<server-ip>:8989`
- Tailscale (Remote): `http://auracore.tail1234.ts.net:8989` or `http://100.x.y.z:8989`

---

## Authentication
- **Admin Endpoints:** Admin session cookie (`auracore_session`) or local loopback connection (`localhost` / `127.0.0.1`).
- **Device Endpoints:** `Authorization: Bearer ac_...` header.

A paired device can use only the profiles granted under **Devices → Profile access**. Existing pairings default to the main profile. The first selected profile is the default when a client omits its profile selector. A configuration token is bound to its configured profile. Profile identifiers in a route, the `X-Profile-ID` header, or query parameters must agree. The same rules cover AuraSync and photos.

Profile management is a separate device permission. Grant it only to an administrator's trusted device. From the admin panel, `PUT /api/v1/admin/devices/{id}/profiles` accepts `{"profiles":["p_admin"],"manage_profiles":false}` with the `X-Aura-Profile-Management: 1` header. An empty profile list revokes data access.

---

## Endpoint Reference

| Method | Endpoint | Auth | Description |
|---|---|---|---|
| `GET` | `/api/v1/state` | None | Server status, setup state, devices count, Tailscale status |
| `POST` | `/api/v1/setup` | None | First-run setup wizard submission |
| `POST` | `/api/v1/login` | None | Admin login (`username`, `password`, and `code` when two-factor is on: an authenticator code or a recovery code; without it the answer is 401 `code_needed`) |
| `POST` | `/api/v1/logout` | Session | Admin logout |
| `GET` | `/api/v1/settings` | Admin | Get system config (the admin account shows only `username`, `two_factor` and `recovery_codes_left`) |
| `PUT` | `/api/v1/settings` | Admin | Update system config |
| `GET` | `/api/v1/tailscale/status` | Admin | Check tsnet Tailscale node connection & IP |
| `POST` | `/api/v1/devices/code` | Admin | Generate 6-digit single-use pairing code |
| `GET` | `/api/v1/link/info` | None | AuraConnect public server info |
| `POST` | `/api/v1/link/claim` | None | Claim pairing code and receive Bearer token |
| `GET` | `/api/v1/link/me` | Device | Validate token & return device profile |
| `GET` | `/api/v1/sync` | Device | Fetch delta sync events (`?since=<millis>`) |
| `POST` | `/api/v1/sync/progress` | Device | Record watch/listen progress |
| `GET` | `/api/v1/profiles` | Device | List profiles |
| `POST` | `/api/v1/profiles` | Device | Legacy-compatible profile upsert |
| `PUT` | `/api/v1/profiles/{id}` | Device | Idempotently create/update profile metadata |
| `GET` | `/api/v1/profiles/{id}/tmdb_rules` | Device | Read per-profile age and genre rules |
| `PUT` | `/api/v1/profiles/{id}/tmdb_rules` | Device | Save per-profile age and genre rules |
| `POST` | `/api/v1/admin/server/restart` | Admin | Gracefully restart AuraCore; the macOS menu-bar app relaunches its server process |
| `POST` | `/api/v1/admin/server/quit` | Admin | Gracefully stop AuraCore; the macOS menu-bar app remains available and shows it as stopped |
| `POST` | `/api/v1/admin/2fa/start` | Admin | New authenticator secret and `otpauth://` link (not on until confirmed) |
| `POST` | `/api/v1/admin/2fa/confirm` | Admin | `{code}`: turns two-factor on; returns 8 one-time recovery codes, shown only once |
| `POST` | `/api/v1/admin/2fa/off` | Admin | `{password}`: turns two-factor off |
| `GET` | `/api/v1/admin/upload` | Admin | Folders files can be uploaded to (music folder, film and TV folders) |
| `PUT` | `/api/v1/admin/upload` | Admin | `?target=&dir=&name=[&replace=1]`, the file as the body: upload into that folder (music, video, subtitle and cover files only; never outside the folder) |
| `GET` | `/api/v1/home/automations` | Admin | AuraHome automations |
| `PUT` | `/api/v1/home/automations` | Admin | Save an automation: `when` (media, device, time, doorbell, person, motion, sound), `only` (time window, days, another device's state), `do` (steps with an optional delay in seconds) |
| `DELETE` | `/api/v1/home/automations/{id}` | Admin | Delete an automation |
| `POST` | `/api/v1/home/automations/{id}/run` | Admin | Run an automation's steps now ("Try it") |
| `GET` | `/api/v1/dns` | Admin | AuraGuard DNS filter (module `dns`, off by default): settings, status, today's numbers, devices seen, this machine's addresses |
| `PUT` | `/api/v1/dns/settings` | Admin | Save the filter's settings: `listen`, `upstreams` (https:// or IP), `router`, `lists`, `block`, `allow`, `devices`, `default_mode` (normal, strict, off), `hide_queries` |
| `PUT` | `/api/v1/dns/devices` | Admin | `{ip, name, mode}`: one device's name and setting (`mode` empty: back to the default) |
| `POST` | `/api/v1/dns/lists/refresh` | Admin | Download the block lists again now |
| `GET` | `/api/v1/dns/queries` | Admin | Latest lookups, newest first (`?client=&blocked=1&n=`) |
| `GET` | `/api/v1/dns/check` | Admin | `?name=&mode=`: would this domain be blocked, and by which list |
| `GET` | `/api/v1/photos/sorted` | Device | The profile's photos sorted: counts per kind (photo, screenshot, document, video), and groups of nearly the same pictures (see AURACONNECT.md) |
| `GET` | `/api/v1/remote/stream` | Device | SSE real-time remote session state stream |
| `POST` | `/api/v1/remote/state` | Device | Publish playback SessionState |
| `POST` | `/api/v1/remote/command` | Device | Send remote control command to target device |

### AuraSync Module (Coretex v1 Event Journal)
| Method | Endpoint | Auth | Description |
|---|---|---|---|
| `GET` | `/healthz` & `/api/v1/sync/healthz` | None | Protocol & service health (`protocolVersion: 1`) |
| `POST` | `/api/v1/sync/events` | Profile / Device | Idempotently append up to 200 state sync events |
| `GET` | `/api/v1/sync/events` | Profile / Device | Fetch page of sync events since timestamp (`sinceMs`) or `cursor` |

### AMC Module (Music Library)
| Method | Endpoint | Auth | Description |
|---|---|---|---|
| `GET` | `/library` | None / Web | In-browser music player & library visualizer |
| `GET` | `/api/v1/library` & `/api/library` | Reader | Library overview stats (tracks, albums, artists) |
| `GET` | `/api/v1/library/artists` & `/api/library/artists` | Reader | List all indexed music artists |
| `GET` | `/api/v1/library/artists/{id}` | Reader | Artist details and albums |
| `GET` | `/api/v1/library/albums` | Reader | List indexed albums (supports `?sort=name/recent/year`) |
| `GET` | `/api/v1/library/albums/{id}` | Reader | Album details and track list |
| `GET` | `/api/v1/library/tracks` | Reader | List all indexed music tracks |
| `GET` | `/api/v1/library/tracks/{id}` | Reader | Track details |
| `GET` | `/api/v1/library/search` | Reader | Fast text search across local library |
| `GET` | `/api/v1/library/cover/{id}` | Device / Signed | Fetch album cover art (supports signed URLs) |
| `GET` | `/api/v1/library/stream/{id}` | Device / Signed | Stream audio with HTTP Range support |
| `GET` | `/api/v1/music/status` | Device | Music module status |
| `GET` | `/api/v1/music/discover` | Device | Search MusicBrainz for albums not yet in library |
| `GET` | `/api/v1/music/search` | Device | Unified search (local library + MusicBrainz) |
| `GET` | `/api/v1/events` & `/api/events` | Device | Live SSE stream for library changes |
| `POST` | `/api/v1/admin/library/scan` | Admin | Trigger immediate music library rescan |

---

## UDP Discovery
- **Port:** `47132`
- **Probe:** `AURA-DISCOVER|1`
- **Response:** `AURA-HERE|1|<server_id>|<server_name>|CORE|<http_port>`
