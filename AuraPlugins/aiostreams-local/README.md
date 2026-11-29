# AIOStreams (local) – AuraStore test plugin

**For testing only.** This plugin is not part of AuraBox, AuraCore or the official AuraStore catalog, and must not ship with them.
It runs your own [AIOStreams](https://github.com/Viren070/AIOStreams) (AGPL-3.0) on your computer, so AuraBox does not depend on a third-party AIOStreams instance.
You set up the debrid services, stream sources and result filters natively in AuraBox.

```
AuraBox ──http (home network)──▶ bridge.mjs :7010 ──loopback──▶ AIOStreams :7011 ──▶ debrid services / addons
```

- **AIOStreams** listens only on `127.0.0.1`. `setup.sh` patches its listen call before building.
- **The bridge** is the only port on the home network. It serves the following paths:
  - `/<token>/manifest.json`: a Stremio-compatible manifest with Aura's settings extension
  - `/<token>/stream/…`: stream lookups
  - `/<token>/aura/settings`: native settings
  - `/api/v1/debrid|proxy|usenet/…`: AIOStreams' own playback links, which carry their own encryption

  Everything else returns 404.
- **The token** in the manifest link is the only key. Keep the link private.
- **Debrid keys** are stored in `data/` (`bridge.json` and AIOStreams' SQLite database). They are never sent back to AuraBox.

## Run

You need Node 24+ and pnpm 11. Build and run with the same Node: AIOStreams has native modules (yencode, better-sqlite3, bcrypt), and they stop loading on another major version. After a Node upgrade, run `./setup.sh` again.

```bash
./setup.sh          # clone the pinned AIOStreams commit and build it (server only)
node bridge.mjs     # start; prints the manifest link
```

Environment variables:

| Variable | Default | Purpose |
| --- | --- | --- |
| `PORT` | `7010` | Bridge port |
| `AIO_PORT` | `7011` | Internal AIOStreams port |
| `AURA_HOST` | first LAN IPv4 address | Address AuraBox uses |
| `AURA_PLUGIN_DATA` | `./data` | Where keys and settings are stored |

## Add it in AuraBox

AuraStore v1 only accepts public HTTPS plugins. A local plugin needs the developer switch, which only exists in developer builds:

| Platform | How to enable the developer switch |
| --- | --- |
| TV | debug or preview build (`:tv:assemblePreview`) |
| Desktop | start with `AURA_DEVELOPER=1` |
| Tablet | build with `-Paura.developer=true` |

Then:

1. Go to **Settings → AuraStore → Add plugin**.
2. Turn on **Allow local plugins**.
3. Paste the manifest link the bridge printed.
4. Review the plugin and install it.
5. Under **Installed**, open **Plugin settings** and add a debrid key.

Without a debrid service, AIOStreams only returns P2P results, and AuraBox does not play those.

## The settings extension

This is a proposal for AuraStore v2. A manifest can point to a settings document:

- **AuraStore JSON manifest:** `capabilities.settings.path`
- **Stremio manifest:** `aura.settings.path`

The path is origin-relative and follows the same rules as `capabilities.streams.path`.

**`GET`** returns the settings document:

```json
{ "schemaVersion": 1, "notice": "optional text",
  "sections": [ { "id": "debrid", "title": "Debrid services", "description": "…",
    "fields": [ { "id": "key.torbox", "type": "secret", "label": "TorBox", "set": false },
                { "id": "source.comet", "type": "toggle", "label": "Comet", "value": true },
                { "id": "maxResolution", "type": "select", "label": "Highest resolution", "value": "2160p",
                  "options": [ { "value": "2160p", "label": "4K" } ] } ] } ] }
```

Field types:

| Type | Behaviour |
| --- | --- |
| `toggle` | On/off switch |
| `select` | One choice from `options` |
| `text` | Free text |
| `secret` | Never returned. `set` shows whether one is stored |

**`PUT`** sends `{ "values": { "<id>": value } }`. Send `null` to clear a secret. The answer is either `{ "ok": true, "settings": … }` or `{ "ok": false, "error": "…" }` with status 400.

AuraBox sends `Accept-Language`, and the plugin answers in that language when it can.
