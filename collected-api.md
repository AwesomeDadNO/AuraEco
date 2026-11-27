# Collected API Specification for AuraSystems (`collected-api.md`)

This document is the master collected reference of all REST, SSE, and WebSocket API endpoints across **AuraCore**, **AMC (AuraMusic Companion)**, and **AuraSync**.

---

## Part 1: AuraCore Master Hub APIs (`/api/v1/...`)

All endpoints (except discovery/info/claim and login) require:
`Authorization: Bearer ac_...`

### 1.1 System & Onboarding Status
* **`GET /api/v1/state`**
  - **Auth:** None
  - **Description:** Returns server state, setup status, connected devices count, Tailscale status, and Debrid count.
  - **Response (`200 OK`):**
    ```json
    {
      "server_id": "core-62488bce",
      "server_name": "AuraCore",
      "setup_complete": true,
      "devices_count": 3,
      "tailscale_active": true,
      "debrid_count": 1,
      "version": "1.0.0"
    }
    ```

* **`POST /api/v1/setup`**
  - **Auth:** None (First-run wizard only)
  - **Payload:**
    ```json
    {
      "server_name": "AuraCore Stua",
      "username": "admin",
      "password": "Password123",
      "music_dir": "/Users/navn/Music",
      "download_dir": "/Users/navn/Downloads/AMC"
    }
    ```

* **`POST /api/v1/login`**
  - **Auth:** None
  - **Payload:** `{"username": "admin", "password": "..."}`
  - **Response:** Sets `auracore_session` cookie.

---

### 1.2 AuraConnect Device Pairing Protocol
* **`GET /api/v1/link/info`**
  - **Auth:** None
  - **Description:** Public server info for AuraConnect discovery.

* **`POST /api/v1/link/claim`**
  - **Auth:** None
  - **Description:** Claims a 6-digit pairing code and receives a permanent Bearer token.
  - **Payload:**
    ```json
    {
      "code": "482199",
      "device_id": "phone-guid-1234",
      "name": "Stue Mobil",
      "type": "PHONE"
    }
    ```
  - **Response (`200 OK`):**
    ```json
    {
      "token": "ac_R9x8aK...",
      "server": { "server_id": "core-62488bce", "server_name": "AuraCore", "type": "CORE" },
      "device": { "id": "phone-guid-1234", "name": "Stue Mobil", "type": "PHONE", "can_stream": true, "can_remote": true }
    }
    ```

* **`GET /api/v1/link/me`**
  - **Auth:** Device Token
  - **Description:** Validates token and returns current device profile.

* **`POST /api/v1/devices/code`**
  - **Auth:** Admin
  - **Description:** Generates a new 6-digit 5-minute single-use pairing code.

---

### 1.3 AIOStreams & Debrid Configuration API
* **`GET /api/v1/aiostreams/config`**
  - **Auth:** Device Token or Admin
  - **Description:** Returns the complete AIOStreams & Debrid configuration for rendering native app settings in AuraBox or AuraAmp.
  - **Response (`200 OK`):**
    ```json
    {
      "aiostreams": {
        "enabled": true,
        "sync_on_pairing": true,
        "max_resolution": "any",
        "preferred_audio": "any",
        "preferred_subtitles": "any",
        "enabled_scrapers": ["torrentio", "knightcrawler", "comet", "annatar", "mediafusion", "knaben"],
        "filter_dupes": true
      },
      "debrid_accounts": [
        { "provider_id": "torbox", "enabled": true, "account_name": "user@domain.com", "is_premium": true },
        { "provider_id": "realdebrid", "enabled": true, "account_name": "user_rd", "is_premium": true }
      ]
    }
    ```

* **`PUT /api/v1/aiostreams/config`**
  - **Auth:** Device Token or Admin
  - **Description:** Allows AuraBox or AuraAmp to update Debrid API keys, scrapers, and quality settings directly from the app. Saves input into SQLite database and returns the updated configuration payload.
  - **Payload:**
    ```json
    {
      "aiostreams": {
        "enabled": true,
        "sync_on_pairing": true,
        "max_resolution": "4k",
        "enabled_scrapers": ["torrentio", "knightcrawler", "comet", "annatar", "mediafusion", "knaben"]
      },
      "debrid_accounts": [
        { "provider_id": "torbox", "enabled": true, "api_key": "YOUR_TORBOX_KEY" },
        { "provider_id": "realdebrid", "enabled": true, "api_key": "YOUR_RD_TOKEN" }
      ]
    }
    ```

* **`GET /api/v1/aiostreams/profile`**
  - **Auth:** Device Token
  - **Description:** Returns synced AIOStreams profile and active Debrid services for a paired device.

* **`GET /api/v1/aiostreams/resolve?media_id=...&profile_id=...`**
  - **Auth:** Device Token
  - **Description:** Resolves ready-to-play stream options for a given movie/show/track ID, applying user profile preferences and TMDB age rating checks.

---

### 1.4 User Profiles & TMDB Rules API
* **`GET /api/v1/profiles`** – List all user profiles.
* **`POST /api/v1/profiles`** – Create or update a user profile (`profile_id`, `name`, `avatar`, `is_kids`).
* **`GET /api/v1/profiles/{id}/aiostreams`** – Fetch profile AIOStreams preferences (`max_resolution`, `preferred_audio`, `preferred_subtitles`, `use_custom`).
* **`PUT /api/v1/profiles/{id}/aiostreams`** – Update profile AIOStreams preferences from client settings UI.
* **`GET /api/v1/profiles/{id}/tmdb_rules`** – Fetch TMDB age rating & genre filtering rules.
* **`PUT /api/v1/profiles/{id}/tmdb_rules`** – Update TMDB age rating & genre filtering rules.

---

### 1.4 AuraRemote (ARC) Protocol API
* **`POST /api/v1/remote/state`**
  - **Auth:** Device Token (Playback Device / TV)
  - **Payload:** `SessionState` JSON (media_id, title, position_ms, duration_ms, audio_track, subtitles).

* **`GET /api/v1/remote/stream`**
  - **Auth:** Device Token (Controller / Mobile)
  - **Description:** SSE real-time event stream pushing live `SessionState` updates from playback devices.

* **`POST /api/v1/remote/command`**
  - **Auth:** Device Token
  - **Payload:**
    ```json
    {
      "target_device_id": "tv-livingroom",
      "action": "PAUSE" // PLAY_TARGET, PAUSE, RESUME, SEEK, PLAY_NEXT_EPISODE, HANDOFF
    }
    ```

---

### 1.5 Delta Synchronization API (`sync_events`)
* **`POST /api/v1/sync/progress`**
  - **Auth:** Device Token
  - **Payload:**
    ```json
    {
      "media_id": "tmdb:movie:550",
      "status": "WATCHING",
      "position_ms": 120000,
      "duration_ms": 7200000
    }
    ```

* **`GET /api/v1/sync?since=<unix_millis>`**
  - **Auth:** Device Token
  - **Description:** Returns all sync events occurring after `since`.

---

## Part 2: AuraMusic Companion (AMC) APIs (`/api/...`)

AMC manages local music indexing, Soulseek, YouTube, Debrid downloads, and audio streaming.

* **`GET /api/library/albums`** – List indexed music albums.
* **`GET /api/library/tracks`** – List indexed music tracks.
* **`GET /api/library/stream/{id}`** – HTTP Range audio streaming endpoint for music tracks.
* **`GET /api/library/cover/{id}`** – Fetch album cover art image.
* **`GET /api/music/search?q=...`** – Combined search across local library + MusicBrainz.
* **`POST /api/music/downloads`** – Enqueue download for album or track via Soulseek, YouTube, or Debrid.
* **`GET /api/events`** – SSE event stream pushing live download progress and library version changes.

---

## Part 3: AuraSync Protocol APIs (`/api/v1/sync/events`)

* **`GET /healthz`** – Node health check.
* **`GET /api/v1/sync/events`** – Raw CRDT sync event stream for node-to-node database replication.
