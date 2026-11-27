# AuraSync service

Standalone Go/SQLite event journal for profile-scoped AuraSync events. It is intentionally separate from AuraMusic Companion (AMC): AMC manages music discovery/downloads, while AuraSync stores only small, validated state events. AuraConnect remains the peer pairing and remote-control transport; this service is the durable sync endpoint for devices that are not online together.

## Run

Requires Go 1.27 or newer. Configure one high-entropy bearer token per profile; token values are secrets and are never written to SQLite or logged.

```sh
export AURASYNC_TOKENS='{"REPLACE_WITH_A_LONG_RANDOM_TOKEN":"profile-id"}'
export AURASYNC_LISTEN='127.0.0.1:47200'
export AURASYNC_DB='./data/aurasync.db'
go run ./cmd/aurasync
```

The default loopback bind is suitable for local development. Binding to a LAN or Tailscale interface requires `AURASYNC_TLS_CERT` and `AURASYNC_TLS_KEY`; place it behind a private network/firewall and issue unique profile tokens. The database and its parent directory are restricted to the service account.

## API v1

All sync routes require `Authorization: Bearer <profile-token>`. A token is bound server-side to exactly one non-guest profile, so clients cannot select another profile in their request. Do not include passwords, API keys, stream URLs, or other integration credentials in event payloads.

- `GET /healthz` — protocol/service health only.
- `POST /api/v1/sync/events` — idempotently append up to 200 validated events.
- `GET /api/v1/sync/events?sinceMs=<timestamp>` — first page after a timestamp.
- `GET /api/v1/sync/events?cursor=<url-encoded-json>` — next stable page, ordered by `updatedAtMs`, `counter`, `deviceId`, and `eventId`.

Push body follows Coretex `SYNC_PROTOCOL_VERSION`:

```json
{
  "protocolVersion": 1,
  "events": [{
    "eventId": "uuid-value",
    "deviceId": "living-room-tv",
    "entity": "watchlist",
    "entityId": "tmdb:movie:12345",
    "action": "set",
    "updatedAtMs": 1795300000000,
    "counter": 0,
    "payload": {"value": true}
  }]
}
```

Pull returns `events`, `hasMore`, and `nextCursor` using the same fields as `AuraSyncCore`. Deletions are retained as tombstone events; duplicate `(profile,eventId)` writes are ignored. SQLite uses WAL mode and an ordered per-profile index. The service does not currently publish SSE/WebSocket events; connected AuraConnect peers continue to exchange immediate updates directly.

## Current integration boundary

AuraBox/AuraAmp currently perform local durable journaling and direct AuraConnect delta sync. This service establishes the persistent cross-session endpoint and shared wire format, but clients do not yet expose server URL/token settings or upload/download through this API. That client binding is a separate integration step; do not describe this service alone as end-to-end cloud sync.
