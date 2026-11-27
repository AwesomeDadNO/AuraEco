# AuraCore – Master Ecosystem Hub & Backend

**AuraCore** is the master ecosystem hub, security kernel, and backend server for **Aura Systems** (powering **AuraBox**, **AuraAmp**, **AuraOS**, and **AuraRemote**).

It acts as the single source of truth for device pairing, real-time remote control session state, SQLite delta syncing, Debrid cloud services, AIOStreams profile distribution, and isolated Tailscale remote access.

---

## Key Capabilities & Features

1. **Master Device Registry & Pairing Kernel (`internal/auth`):**
   - Central device registry for Phones, TVs, Desktops, and Tablets.
   - 6-digit AuraConnect pin code pairing with cryptographic Bearer token generation (`ac_...`).
   - Granular permission scopes (`can_remote`, `can_stream`, `can_download`, `is_admin`).

2. **Web Onboarding & Admin Dashboard (`internal/web`):**
   - **First-Run Setup Wizard (`/setup`):** Initialize Admin account, server name, and storage directories directly in the browser.
   - **Admin Dashboard (`/`):** Real-time overview of paired devices, Tailscale status, connected Debrid services (Torbox, Real-Debrid, AllDebrid), and AIOStreams.

3. **AuraRemote Protocol (ARC) Hub (`internal/remote`):**
   - Low-latency (<50ms) bidirectional WebSockets/SSE session state streaming.
   - TV (`AuraBox`) continuously publishes `SessionState` (now playing, season/episode, playback position, audio/subtitles, smart queue).
   - Phone (`AuraAmp` / `AuraRemote`) receives context views and controls playback (`PLAY_TARGET`, `PAUSE`, `SEEK`, `PLAY_NEXT_EPISODE`, `HANDOFF`).

4. **AuraStreams (`internal/stream`):**
   - AuraCore resolves streams through the AIOStreams endpoint configured centrally by the administrator; client apps do not need server URLs or provider credentials.
   - The administrator stores the AIOStreams endpoint and exported user profile in AuraCore. Newly paired devices then use the shared service and per-profile playback preferences.

5. **Isolated Tailscale Mesh Integration (`internal/network`):**
   - Embedded `tailscale.com/tsnet` node running in user-space (zero root/sudo required).
   - Exposes **ONLY** `AuraCore` services over Tailscale without exposing the host OS.
   - Configurable from the Web Dashboard (Auth Key, Hostname, MagicDNS, optional HTTPS).

6. **SQLite Delta Sync Engine & AuraSync Journal (`internal/aurasync`, `internal/database`):**
   - Embedded Coretex v1 durable event journal (`POST/GET /api/v1/sync/events`, `healthz`).
   - Profile-scoped append-only event log with Last-Write-Wins / CRDT principles.
   - Syncs watch progress (`media-progress`), custom lists/watchlists (`custom-list`), liked tracks, and watched episodes.

7. **AuraMusic Companion (AMC) Engine (`internal/amc`):**
   - Built-in music library scanner, ID3 tag extraction, cover art caching, and HTTP Range streaming.
   - Live update stream (`/api/events` and `/api/v1/events`) with Server-Sent Events.
   - Multi-source search (MusicBrainz, Soulseek, YouTube, Knaben, Prowlarr) and background download manager using Debrid cloud transfers.
   - In-browser music player web UI (`/library`).

---

## Installation & Getting Started

### macOS
1. Unzip `AuraCore-<version>-macOS.zip` and move `AuraCore.app` to `/Applications`.
2. First time: Right-click `AuraCore.app` → **Open** → **Open**.
3. The Admin setup wizard opens automatically at `http://localhost:8989/setup`.

### Windows
1. Double-click `AuraCore-<version>-Windows-x64.exe` (or `ARM64.exe`).
2. If prompted by Windows Defender, click **More info** → **Run anyway**.
3. Allow private network access in the Windows Firewall prompt so Aura devices can discover AuraCore via UDP 47132.

### Linux & Raspberry Pi
1. Extract and run:
   ```bash
   tar xzf AuraCore-*-Linux-*.tar.gz
   ./auracore
   ```
2. Open `http://localhost:8989` in your browser.

---

## Project Structure

```text
AuraCore/
├── cmd/
│   └── auracore/          # Main application entry point
├── internal/
│   ├── auth/              # Security Master Kernel & Device Registry
│   ├── config/            # Settings persistence (~/.config/auracore/config.json)
│   ├── database/          # SQLite driver, schema migrations, and sync_events engine
│   ├── debrid/            # Torbox, Real-Debrid, AllDebrid integrations
│   ├── network/           # Tailscale tsnet integration & UDP discovery
│   ├── remote/            # AuraRemote (ARC) WebSocket Session State Hub
│   ├── stream/            # AIOStreams engine adapted for Aura/AuraBox
│   └── web/               # Setup Wizard, Admin Web Dashboard, & REST/WS API
├── docs/                  # Architectural documentation
└── scripts/release.sh     # Multi-platform release builder
```

---

## License

Part of the **Aura System** ecosystem.
