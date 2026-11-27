# AIOStreams & Debrid API Specification (`aio.md`)

This specification documents all **AIOStreams** aggregation, Debrid cloud stream resolution, and configuration API capabilities provided by **AuraCore** for client applications (**AuraBox**, **AuraAmp**, **AuraOS**, **AuraRemote**).

By utilizing these endpoints, client applications can render native setting screens inside the app, manage Debrid API keys, select content scrapers, and resolve playable stream URLs directly through AuraCore—**eliminating the need for UltraMax or third-party addons**.

---

## 1. Overview & Architecture

AuraCore hosts the central AIOStreams engine, storing all configuration options and Debrid credentials in its local SQLite database (`auracore.db`).

```mermaid
flowchart TD
    subgraph ClientApps [Aura Apps (AuraBox / AuraAmp)]
        AppUI[AuraBox Settings Screen]
        AppPlayer[AuraBox Player - ExoPlayer/Media3/AVPlayer]
    end

    subgraph AuraCoreSystem [AuraCore Master Server]
        APIConfig[GET/PUT /api/v1/aiostreams/config]
        APIResolve[GET /api/v1/aiostreams/resolve]
        AIOEngine[AIOStreams Aggregator Engine]
        SQLiteDB[(SQLite Database - auracore.db)]
    end

    subgraph ExternalSources [Debrid Clouds & Scrapers]
        Debrid[Torbox / Real-Debrid / AllDebrid / Premiumize]
        Scrapers[Torrentio / KnightCrawler / Comet / Annatar / MediaFusion / Knaben]
    end

    AppUI <-->|Read & Update Settings| APIConfig
    AppPlayer <-->|Resolve Stream URLs| APIResolve
    APIConfig <--> SQLiteDB
    APIResolve <--> AIOEngine
    AIOEngine <--> Debrid
    AIOEngine <--> Scrapers
```

---

## 2. API Endpoint Reference

All client endpoints require device authorization:
`Authorization: Bearer ac_...`

---

### 2.1 Fetch App Settings & Debrid Accounts
* **`GET /api/v1/aiostreams/config`**
* **Auth:** Device Token or Admin Session
* **Description:** Returns the complete AIOStreams & Debrid configuration stored in SQLite, used to render native settings screens inside AuraBox or AuraAmp.
* **Response (`200 OK`):**
```json
{
  "aiostreams": {
    "enabled": true,
    "sync_on_pairing": true,
    "max_resolution": "4k",
    "preferred_audio": "any",
    "preferred_subtitles": "any",
    "enabled_scrapers": [
      "torrentio",
      "knightcrawler",
      "comet",
      "annatar",
      "mediafusion",
      "knaben"
    ],
    "sorter_keys": [
      "quality",
      "debrid",
      "seeders"
    ],
    "filter_dupes": true,
    "updated_at": 1732385400000
  },
  "debrid_accounts": [
    {
      "provider_id": "torbox",
      "enabled": true,
      "api_key": "YOUR_TORBOX_KEY",
      "account_name": "user@domain.com",
      "is_premium": true,
      "updated_at": 1732385400000
    },
    {
      "provider_id": "realdebrid",
      "enabled": true,
      "api_key": "YOUR_RD_TOKEN",
      "account_name": "user_rd",
      "is_premium": true,
      "updated_at": 1732385400000
    },
    {
      "provider_id": "alldebrid",
      "enabled": false,
      "api_key": "",
      "is_premium": false,
      "updated_at": 1732385400000
    },
    {
      "provider_id": "premiumize",
      "enabled": false,
      "api_key": "",
      "is_premium": false,
      "updated_at": 1732385400000
    }
  ]
}
```

### 2.2 Profile-Based User Preferences (Minimal UI & Secrets Hidden)
* **`GET /api/v1/profiles/{id}/aiostreams`**
  - **Auth:** Device Token
  - **Description:** Returns the per-profile minimal user preferences (Resolution, Languages, Subtitles, Custom flag) without exposing any Debrid keys or secrets.
  - **Response (`200 OK`):**
    ```json
    {
      "profile_id": "p_kids",
      "use_custom": true,
      "max_resolution": "1080p",
      "preferred_audio": "no",
      "preferred_subtitles": "no",
      "filter_dupes": true,
      "max_results": 10
    }
    ```

* **`PUT /api/v1/profiles/{id}/aiostreams`**
  - **Auth:** Device Token
  - **Description:** Saves per-profile minimal user preferences directly from AuraBox or AuraAmp settings UI.
  - **Payload:**
    ```json
    {
      "use_custom": true,
      "max_resolution": "1080p",
      "preferred_audio": "no",
      "preferred_subtitles": "no",
      "filter_dupes": true
    }
    ```

---

### 2.3 TMDB Age Rating & Kids Profile Filtering
* **`GET /api/v1/profiles/{id}/tmdb_rules`**
  - **Auth:** Device Token
  - **Description:** Returns max TMDB age rating (e.g. `PG-13`, `G`, `R`) and allowed/disallowed genres for a profile.
  - **Response (`200 OK`):**
    ```json
    {
      "profile_id": "p_kids",
      "max_age_rating": "PG",
      "allowed_genres": ["Animation", "Family", "Comedy"],
      "disallowed_genres": ["Horror", "Thriller"]
    }
    ```

---

### 2.4 Update Global Settings from App (Admin)
* **`PUT /api/v1/aiostreams/config`**
* **Auth:** Device Token or Admin Session
* **Description:** Allows client applications to save updated Debrid API keys, scraper toggles, quality limits, and format filters into AuraCore's SQLite DB. All fields are optional.
* **Payload:**
```json
{
  "aiostreams": {
    "enabled": true,
    "sync_on_pairing": true,
    "max_resolution": "1080p",
    "preferred_audio": "no",
    "preferred_subtitles": "no",
    "enabled_scrapers": [
      "torrentio",
      "knightcrawler",
      "comet",
      "knaben"
    ],
    "filter_dupes": true
  },
  "debrid_accounts": [
    {
      "provider_id": "torbox",
      "enabled": true,
      "api_key": "NEW_TORBOX_API_KEY"
    },
    {
      "provider_id": "realdebrid",
      "enabled": true,
      "api_key": "NEW_REALDEBRID_TOKEN"
    }
  ]
}
```
* **Response (`200 OK`):** Returns updated AIOStreams config JSON (same format as `GET`).

---

### 2.3 Fetch Synced Device Profile (On Pairing)
* **`GET /api/v1/aiostreams/profile`**
* **Auth:** Device Token
* **Description:** Called when a new device pairs with AuraCore to receive active Debrid services and feature flags.
* **Response (`200 OK`):**
```json
{
  "server_id": "core-62488bce",
  "server_name": "AuraCore Stua",
  "device_id": "aurabox-tv-1",
  "aiostreams": {
    "enabled": true,
    "sync_on_pairing": true,
    "max_resolution": "4k"
  },
  "debrid_services": [
    "torbox",
    "realdebrid"
  ],
  "can_stream": true,
  "can_download": true
}
```

---

### 2.4 Resolve Playable Stream Links
* **`GET /api/v1/aiostreams/resolve?media_id=...`**
* **Auth:** Device Token
* **Description:** Aggregates streams from active scrapers, resolves debrid stream links, and returns playable URLs.
* **Query Parameters:**
  - `media_id` (Required): Movie, TV Episode, or Music Track ID (e.g. `tmdb:movie:550`, `tmdb:tv:6789:s01e04`, `mbid:track:12345`).
* **Response (`200 OK`):**
```json
{
  "streams": [
    {
      "id": "st_torbox_tmdb:movie:550",
      "title": "AuraStream via torbox (1080p Remux)",
      "quality": "1080p",
      "source": "torbox",
      "format": "STREAM",
      "size": 15480000000,
      "url": "http://192.168.1.100:8989/api/v1/stream/tmdb:movie:550?provider=torbox",
      "is_debrid": true,
      "is_direct": true,
      "provider_id": "torbox"
    },
    {
      "id": "st_realdebrid_tmdb:movie:550",
      "title": "AuraStream via realdebrid (4K HDR)",
      "quality": "4K",
      "source": "realdebrid",
      "format": "STREAM",
      "size": 42000000000,
      "url": "http://192.168.1.100:8989/api/v1/stream/tmdb:movie:550?provider=realdebrid",
      "is_debrid": true,
      "is_direct": true,
      "provider_id": "realdebrid"
    }
  ]
}
```

---

### 2.5 Admin Stream Resolver Test
* **`GET /api/v1/admin/aiostreams/test?media_id=...`**
* **Auth:** Admin Session / Localhost
* **Description:** Used by the Web Admin Dashboard to test stream resolution without a device token.

---

## 3. Database Schema Matrix (`auracore.db`)

All columns are non-mandatory and support default fallback values.

### Table: `debrid_accounts`
| Column | Type | Description |
|---|---|---|
| `provider_id` | `TEXT PRIMARY KEY` | `torbox`, `realdebrid`, `alldebrid`, `premiumize` |
| `enabled` | `INTEGER` | `1` = enabled, `0` = disabled |
| `api_key` | `TEXT` | API key or access token |
| `refresh_token` | `TEXT` | OAuth refresh token |
| `expires_at` | `INTEGER` | Token expiration UNIX timestamp |
| `account_name` | `TEXT` | Account username or email |
| `is_premium` | `INTEGER` | `1` = premium active, `0` = free |
| `updated_at` | `INTEGER` | UNIX timestamp in milliseconds |

### Table: `aiostreams_config`
| Column | Type | Description |
|---|---|---|
| `id` | `INTEGER PRIMARY KEY` | Row ID (default `1`) |
| `enabled` | `INTEGER` | Master AIOStreams toggle (`1`/`0`) |
| `sync_on_pairing` | `INTEGER` | Auto-sync profile to new devices (`1`/`0`) |
| `max_resolution` | `TEXT` | `any`, `4k`, `1080p`, `720p` |
| `preferred_audio` | `TEXT` | Preferred audio language (`no`, `en`, `any`) |
| `preferred_subtitles` | `TEXT` | Preferred subtitle language (`no`, `en`, `any`) |
| `enabled_scrapers` | `TEXT` | JSON list of active scrapers |
| `sorter_keys` | `TEXT` | JSON list of sorting keys (`["quality","debrid","seeders"]`) |
| `filter_dupes` | `INTEGER` | Deduplicate identical streams (`1`/`0`) |
| `updated_at` | `INTEGER` | UNIX timestamp in milliseconds |

---

## 4. Client Code Examples (AuraBox / Kotlin / Compose)

### Saving Settings from AuraBox Settings Screen
```kotlin
suspend fun saveAioSettings(
    coreBaseUrl: String,
    bearerToken: String,
    torboxApiKey: String,
    maxRes: String
): Boolean {
    val payload = """
        {
          "aiostreams": {
            "enabled": true,
            "max_resolution": "$maxRes"
          },
          "debrid_accounts": [
            { "provider_id": "torbox", "enabled": true, "api_key": "$torboxApiKey" }
          ]
        }
    """.trimIndent()

    val response = httpClient.post("$coreBaseUrl/api/v1/aiostreams/config") {
        header("Authorization", "Bearer $bearerToken")
        contentType(ContentType.Application.Json)
        setBody(payload)
    }
    return response.status == HttpStatusCode.OK
}
```

### Resolving & Playing Streams in AuraBox
```kotlin
suspend fun playMedia(coreBaseUrl: String, bearerToken: String, mediaId: String) {
    val response = httpClient.get("$coreBaseUrl/api/v1/aiostreams/resolve?media_id=$mediaId") {
        header("Authorization", "Bearer $bearerToken")
    }.body<ResolveResponse>()

    val stream = response.streams.firstOrNull() ?: return
    exoPlayer.setMediaItem(MediaItem.fromUri(stream.url))
    exoPlayer.prepare()
    exoPlayer.play()
}
```
