# AuraAmp Mobile Audio API Integration Guide (`API.md`)

This API specification defines how **AuraAmp** (Android & iOS mobile audio app) interacts with **AuraCore** and **AMC**.

---

## 1. Device Pairing (AuraConnect Sender Protocol)

1. **UDP Discovery:** Broadcast `AURA-DISCOVER|1` on UDP port `47132`.
2. **Claim Code:** When user enters the 6-digit code shown on AuraCore or TV:
   ```http
   POST /api/v1/link/claim
   Content-Type: application/json

   {
     "code": "482199",
     "device_id": "auraamp-phone-guid",
     "name": "Min Mobil",
     "type": "PHONE"
   }
   ```
3. Store the returned Bearer `token` securely (`Authorization: Bearer ac_...`).

---

## 2. Music Search & Streaming via AMC

1. **Search Music:**
   ```http
   GET /api/music/search?q=Sleep+Token
   Authorization: Bearer ac_...
   ```
   Returns local library tracks, MusicBrainz albums, and direct sources (Soulseek, YouTube).

2. **Audio Streaming:**
   ```http
   GET /api/library/stream/{track_id}
   Authorization: Bearer ac_...
   ```
   Stream directly into ExoPlayer / Media3 / AVPlayer using HTTP Range headers.

3. **Enqueue Track/Album Download:**
   ```http
   POST /api/music/downloads
   Authorization: Bearer ac_...
   Content-Type: application/json

   {
     "artist": "Sleep Token",
     "title": "Look to Windward"
   }
   ```

---

## 3. AuraRemote (ARC) – Smart Remote Control for TV

AuraAmp acts as a real-time smart remote for TV devices running AuraBox / AuraOS.

1. **Subscribe to Live TV Playback State:**
   ```http
   GET /api/v1/remote/stream
   Authorization: Bearer ac_...
   Accept: text/event-stream
   ```
   Receives SSE event stream containing TV's current title, episode, position, and smart queue.

2. **Send Remote Control Commands to TV:**
   ```http
   POST /api/v1/remote/command
   Authorization: Bearer ac_...
   Content-Type: application/json

   {
     "target_device_id": "tv-livingroom",
     "action": "PLAY_TARGET",
     "payload": {
       "media_id": "tmdb:tv:6789:s02e06",
       "start_position_ms": 0
     }
   }
   ```
   *Actions:* `PLAY_TARGET`, `PAUSE`, `RESUME`, `SEEK`, `PLAY_NEXT_EPISODE`, `CHANGE_TRACK`, `HANDOFF`.

---

## 4. Playback Progress & List Syncing

Sync listening progress with AuraCore:
```http
POST /api/v1/sync/progress
Authorization: Bearer ac_...

{
  "media_id": "mbid:track:12345",
  "status": "COMPLETED",
  "position_ms": 240000,
  "duration_ms": 240000
}
```
Fetch sync delta: `GET /api/v1/sync?since=<unix_millis>`.
