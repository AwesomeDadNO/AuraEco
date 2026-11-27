# Pairing Aura apps with AMC

How AuraAmp (phone), AuraOS (TV) and other Aura apps find AuraMusic Companion and pair with it. It follows AuraConnect's model: find the device on the home network, type a six-digit code once, then reconnect automatically. Unlike AuraConnect, AMC is a server, so after pairing the app talks to it over plain HTTP with its own device token.

## 1. Find AMC (discovery)

AMC answers AuraCortex's own discovery probe (`TcpTransport.startDiscovery` in `coretex.kt`):

- The app broadcasts `AURA-DISCOVER|1` to UDP port **47132**.
- AMC replies `AURA-HERE|1|<server_id>|<server_name>|SERVER|<http_port>` (fields escaped like `ConnectCodec.joinFields`).
- The reply's source IP + `http_port` is the base URL, e.g. `http://192.168.1.10:8484`.

The device type is **`SERVER`**. Apps built before this type existed skip the reply, because `AuraConnect.DeviceType` has no `SERVER` entry, so AMC never shows up as something to pair with over AuraConnect. To list AMC servers, an app either:

- adds `SERVER` to `AuraConnect.DeviceType` and keeps it out of the AuraConnect device lists (AuraConnect pairing with a `SERVER` must never be attempted); or
- sends the same probe itself and keeps only `SERVER` replies (about 30 lines; the format above is all it needs).

Manual fallback: the person types the address shown on the AMC admin page. `GET /api/link/info` confirms it is AMC.

**Reconnecting after the IP changes:** remember `server_id`, not the address. If a request fails, probe again and use the reply whose `server_id` matches.

## 2. Pair with a code

Codes are six digits, valid for 5 minutes, and single-use. They come from:

- **The AMC admin page:** the "Koble til en enhet" button.
- **A paired app that may invite:** `POST /api/link/invite`. Phones, tablets and desktops may invite by default; TVs and speakers may not unless the admin allows it.

To claim a code:

```
POST /api/link/claim
Content-Type: application/json

{"code": "123456", "device_id": "<AuraCortex deviceId>", "name": "Stue-TV", "type": "TV"}
```

- `device_id`: reuse the app's AuraCortex `deviceId`, matching `^[A-Za-z0-9._:\-]{1,128}$`. Pairing again with the same id replaces the old token.
- `type`: one of `PHONE`, `TABLET`, `TV`, `DESKTOP`, `AMP`.
- `name`: at most 48 characters; control characters are stripped.

The `200` response:

```json
{"token": "amc_…", "server": {"server_id": "amc-…", "server_name": "…", "type": "SERVER", "api": 1},
 "device": {"device_id": "…", "name": "…", "type": "TV", "can_invite": false}}
```

Store `token` in the app's credential storage. It is shown only this once; AMC keeps only a hash.

| Status | `error` | Meaning |
|---|---|---|
| 400 | `bad_device` | `device_id`, `name` or `type` is invalid; the code is **not** used up |
| 403 | `wrong_code` | Wrong, used or expired code |
| 429 | `too_many_attempts` | Too many wrong codes from this address; honour `Retry-After` |

## 3. After pairing

Send `Authorization: Bearer <token>` on every request. A `401` with `"error": "unpaired"` means the admin removed the device; drop the token and offer to pair again.

| Request | Purpose |
|---|---|
| `GET /api/link/info` (no token) | Server id, name and API version |
| `GET /api/link/me` | Checks the token; returns server and device |
| `POST /api/link/invite` | New six-digit code for another device: `{"code", "expires_at", "server"}`. Returns 403 `not_allowed` if this device may not invite. |
| `DELETE /api/link/me` | Unpair this device ("Glem server" in the app) |

The library, search and streaming endpoints will use the same token.

## 4. Letting the TV in from the phone

1. The phone (already paired with AMC) calls `POST /api/link/invite`.
2. The person gets the code onto the TV in one of two ways:
   - **Typed:** the phone shows the code, and the person types it on the TV under *Innstillinger → AuraMusic Companion*. This needs no AuraConnect pairing.
   - **Sent automatically:** the phone sends `credential.offer` over its existing AuraConnect pairing with the TV, with `{"kind": "amc-link", "server_id", "server_name", "base": "http://ip:port", "code"}`. The TV claims the code itself. As with the Deezer ARL, the TV only accepts this inside its armed one-transfer window. The code is short-lived and single-use, but it still grants access, so it must not ride an unarmed pair.

On the admin page, the TV then shows as "paret via \<phone name\>".

## Security notes

- **Plain HTTP on the home network**, like Plex and Jellyfin on a LAN. Tokens and codes travel unencrypted on the local network. HTTPS with a pinned certificate is a possible later step.
- **Guessing codes is hopeless.** Each address gets 10 wrong codes per 15 minutes. After 20 wrong codes from anyone within 5 minutes, every open code is cancelled.
- **Discovery replies only to private, loopback and link-local addresses,** at most 20 replies per second.
- **Admin and app access are separate.** The admin page needs the admin login; app tokens cannot reach admin endpoints.
