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

---

## Endpoint Reference

| Method | Endpoint | Auth | Description |
|---|---|---|---|
| `GET` | `/api/v1/state` | None | Server status, setup state, devices count, Tailscale status |
| `POST` | `/api/v1/setup` | None | First-run setup wizard submission |
| `POST` | `/api/v1/login` | None | Admin login |
| `POST` | `/api/v1/logout` | Session | Admin logout |
| `GET` | `/api/v1/settings` | Admin | Get system config |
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
