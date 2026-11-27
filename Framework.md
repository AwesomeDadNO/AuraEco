# AuraSystems Master Architecture Framework (`Framework.md`)

Welcome to the unified architecture framework for the **AuraSystems** ecosystem. This document defines how **AuraCore** acts as the central intelligence hub, security kernel, and synchronization master, connecting client applications (**AuraBox**, **AuraAmp**, **AuraOS**, **AuraRemote**) via the **AuraConnect** protocol and **AuraRemote (ARC)** session state engine.

---

## 1. System Philosophy & High-Level Architecture

The AuraSystems ecosystem separates heavy server-side processing, state management, and media resolution from client application rendering.

```mermaid
flowchart TD
    subgraph EcosystemClients [Client Applications (App Shells)]
        AuraAmp[AuraAmp - Mobile Audio App]
        AuraBox[AuraBox / AuraOS - TV, Tablet, Desktop]
        AuraRemote[AuraRemote - Companion Controller]
    end

    subgraph CoreBackend [AuraCore Master Hub (Go)]
        AuthKernel[Security & Pairing Kernel]
        ARCHub[AuraRemote ARC Session Hub]
        SyncEngine[SQLite sync_events Engine]
        AIOEngine[AIOStreams & Debrid Distribution]
        TSNet[Tailscale tsnet User-Space Node]
    end

    subgraph Companions [Specialized Companions]
        AMC[AMC - Music Library & Downloader]
    end

    EcosystemClients <-->|UDP 47132 + 6-digit Pairing| AuthKernel
    EcosystemClients <-->|WebSockets / SSE <50ms| ARCHub
    EcosystemClients <-->|AIOStreams / Debrid Stream Resolution| AIOEngine
    EcosystemClients <-->|Delta Sync GET/POST| SyncEngine

    AMC <-->|Local Library & Direct Downloads| CoreBackend
    TSNet <-->|WireGuard Mesh Tunnel| EcosystemClients
```

### Core Design Principles:
1. **AuraCore as the Ecosystem Hub:** `AuraCore` is the single source of truth for device pairing, authentication, watch state, playlists, stream resolution, and remote control.
2. **Zero-Configuration Per-Device Sync:** Devices do not require individual Debrid API keys or manual AIOStreams addon setups. Once a device is paired with `AuraCore` via `AuraConnect`, it automatically inherits all configured Debrid services (Torbox, Real-Debrid) and stream profiles.
3. **App-Level Tailscale Mesh (`tsnet`):** Remote access outside the home network runs inside `AuraCore` via `tailscale.com/tsnet`. Only `AuraCore` APIs and streams are exposed—never the entire host machine.
4. **Sub-50ms Remote Control (ARC):** AuraRemote (ARC) operates over bidirectional WebSockets and SSE. TV apps (`AuraBox`/`AuraOS`) publish live `SessionState` continuously, allowing mobile devices (`AuraAmp`/`AuraRemote`) to serve as context-aware smart remotes.

---

## 2. AuraConnect Protocol & Device Pairing Lifecycle

AuraConnect handles local discovery and persistent 6-digit device pairing across all platforms.

### Step 1: UDP Discovery (Port 47132)
1. **Client Broadcast:** The client sends an unencrypted UDP broadcast packet on port `47132`:
   ```text
   AURA-DISCOVER|1
   ```
2. **AuraCore / AMC Reply:** AuraCore responds on the same socket:
   ```text
   AURA-HERE|1|<server_id>|<server_name>|CORE|<http_port>
   ```
   *Example:* `AURA-HERE|1|core-62488bce|AuraCore Stua|CORE|8989`

### Step 2: 6-Digit Pairing & Token Claim
1. The user generates a 6-digit single-use pairing code (valid 5 minutes) via the AuraCore Admin Dashboard (`POST /api/v1/devices/code`).
2. The client app claims the code:
   ```http
   POST /api/v1/link/claim
   Content-Type: application/json

   {
     "code": "482199",
     "device_id": "phone-guid-1234",
     "name": "Stue Mobil",
     "type": "PHONE"
   }
   ```
3. **AuraCore Response:**
   ```json
   {
     "token": "ac_R9x8aK...2a1b",
     "server": {
       "server_id": "core-62488bce",
       "server_name": "AuraCore Stua",
       "type": "CORE"
     },
     "device": {
       "id": "phone-guid-1234",
       "name": "Stue Mobil",
       "type": "PHONE",
       "can_stream": true,
       "can_remote": true,
       "can_download": true
     }
   }
   ```
4. The client stores `token` in secure device storage and attaches `Authorization: Bearer ac_...` to all subsequent HTTP, SSE, and WebSocket requests.

---

## 3. AuraRemote (ARC) Protocol & Session State Engine

Traditional casting (Chromecast/AirPlay) sends a blind URL to a "dumb" TV screen. AuraRemote (ARC) turns mobile devices into **context-aware smart controllers** that read and control the TV's live UI context.

### SessionState Flow
1. **TV (`AuraBox`) Publishes Live State:**
   ```http
   POST /api/v1/remote/state
   Authorization: Bearer ac_...
   Content-Type: application/json

   {
     "media_id": "tmdb:tv:6789:s02e05",
     "title": "Fight Club",
     "series_id": "tmdb:tv:6789",
     "season": 2,
     "episode": 5,
     "position_ms": 120000,
     "duration_ms": 7200000,
     "is_playing": true,
     "audio_track": "5.1 Surround",
     "subtitle_track": "Norsk",
     "smart_queue": [
       { "id": "tmdb:tv:6789:s02e06", "title": "Episode 6: The Aftermath" }
     ]
   }
   ```

2. **Mobile App (`AuraAmp` / `AuraRemote`) Subscribes to SSE Stream:**
   `GET /api/v1/remote/stream` (receives real-time state broadcasts).

3. **Mobile App Sends Remote Command:**
   ```http
   POST /api/v1/remote/command
   Authorization: Bearer ac_...
   Content-Type: application/json

   {
     "target_device_id": "living-room-tv",
     "action": "PAUSE",
     "payload": {}
   }
   ```

Supported Actions: `PLAY_TARGET`, `PAUSE`, `RESUME`, `SEEK`, `PLAY_NEXT_EPISODE`, `CHANGE_TRACK`, `HANDOFF`.

---

## 4. Integrated AIOStreams & Debrid Engine

AuraCore integrates **AIOStreams** and Debrid account management (Torbox, Real-Debrid) centrally.

1. **Profile Syncing:** On pairing, client apps fetch `GET /api/v1/aiostreams/profile`.
2. **Stream Resolution:** When a user selects a title, the client calls `GET /api/v1/aiostreams/resolve?media_id=tmdb:movie:550`.
3. AuraCore returns ready-to-play stream URLs (`http://192.168.1.100:8989/api/v1/stream/...`) that feed directly into player frameworks (ExoPlayer / Media3 / AVPlayer).

---

## 5. SQLite Delta Synchronization (`sync_events`)

To keep watch history, playback position, and watchlists synced across all devices (even after being offline):

1. **Progress Tracking:** Clients send playback progress via `POST /api/v1/sync/progress`.
2. **Append-Only Log:** AuraCore records events in `sync_events` with Hybrid Logical Timestamps.
3. **Conflict Resolution:** Last-Write-Wins (LWW) ensures offline edits automatically merge cleanly when reconnecting.
4. **Delta Retrieval:** Clients fetch updates with `GET /api/v1/sync?since=<unix_millis>`.

---

## 6. Remote Access via Tailscale (`tsnet`)

AuraCore embeds `tailscale.com/tsnet` directly in memory:
- **No OS installation required.**
- Exposes `AuraCore` ports over your private WireGuard mesh.
- Clients connect seamlessly from 5G/4G or external Wi-Fi using Tailscale IP (`100.x.y.z`) or MagicDNS (`http://auracore.tail1234.ts.net:8989`) with the exact same Bearer token.
