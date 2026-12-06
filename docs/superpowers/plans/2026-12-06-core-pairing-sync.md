# AuraCore connection and synchronization implementation plan

> Execute inline using test-driven changes; preserve unrelated working-tree changes.

**Goal:** Repair Core profile sync and AuraStore interactions; one AuraCore settings section with separate restore files and live data sync, plus QR/code pairing without a manual fingerprint field.

**Architecture:** Keep the authoritative AuraConnect snapshot behind the AuraCore user-facing connection. QR carries a bounded, versioned one-use pairing payload and the verified server fingerprint. Code-only pairing must authenticate the server without silently trusting unauthenticated discovery metadata. Discovery supplies candidates only. Keep existing credentials and grants intact.

**Spec:** User request in this chat, 6 December 2026. AuraRemote settings are deferred; photo backup belongs in AuraPhotos.

- [ ] Reproduce obsolete Core `/sync` UI requests. Add canonical profile-state summary backed by the current snapshot; switch Core UI to supported profile endpoints and test auth/profile isolation.
- [ ] Reproduce AuraStore actions on Android and fix the actual failure, including visible bounded error/retry handling.
- [ ] Consolidate Box settings under AuraCore. Remove standalone AuraConnect/AuraSync settings entries. Keep restoration-file backup distinct from bidirectional sync; make manual sync push and pull and report failures.
- [ ] Improve discovery for real LAN interfaces and local-network permissions, with explicit code entry after selecting a discovered server.
- [ ] Add versioned Core QR pairing payload/display and Box scanner (Android first), bounded parsing, expiry, pinned identity and one-use authorization. Add secure code-only confirmation without exposing a manual key field.
- [ ] Verify Core routes, pairing negatives, archive/sync behavior, desktop/Android/TV compilation, actual scanner/buttons where a device is available. Build/install updated phone preview after checks; save artifacts and accurate notes under AuraReleases.

## Current findings

- Core UI still calls removed `/api/v1/sync/manage/profiles` and `/api/v1/sync/profile/{id}/state` routes.
- Core serves `/api/v1/profiles`; profile metadata is SQL-backed and app content lives in the AuraConnect snapshot. UI must not restore a second obsolete data store.
- Box requires an out-of-band certificate pin for a new self-signed Core, but exposes it as an unexplained manual field. QR can carry the pin; code flow needs authenticated key confirmation, not automatic trust of discovery.
- LAN probing sends only the global broadcast. Interface broadcasts, loopback/Core-local discovery and permission handling need verification.

## Checkpoint 2026-12-06

Implemented and verified in source:
- Persist progress/watchlist/like dispatch events in the authoritative AuraConnect snapshot, before broadcast.
- Credential-free GET /api/v1/profiles/{id}/state with profile grants; Box and Core dashboard use the canonical route.
- Server-owned profile projections cannot be overwritten by uploaded snapshots.
- Legacy casting retains its previous authorization; legacy profile events gain an additional profile-grant check. Guarded transport retains its existing strict scope checks.
- Core dashboard reads /api/v1/profiles and removes obsolete management buttons rather than invoking deleted routes.
- Box settings put Core connection first, collect sync under Core, and remove the standalone AuraSync tab/AuraConnect panel.
- Manual Box sync pushes local watchlist/like differences, pulls authoritative state, refreshes the UI, and reports failure instead of unconditional success.
- LAN discovery sends per-interface broadcasts as well as the limited broadcast.
- AuraStore tab selection is owned by its controller so a store reload does not reset it. Still requires physical regression verification; user confirmed original Installed button was unresponsive.
- Core generates QR PNG locally (pinned go-qrcode dependency). QR includes TLS pin, address, server ID, one-use pairing code and expiry.
- Android Box includes Google Code Scanner, validates bounded/versioned QR data and pairs with the embedded trusted pin. TV hides scanning without camera hardware. QR flow compiles; not yet exercised against the installed Core/phone.

Verification:
- Full Core go test ./... passed after QR additions; earlier profile/dispatch tests also passed with -race.
- Box targeted tests: AuraManualSyncTest, AuraStoreTest, CorePairingQrTest, CoreGuardRoutingTest, AuraGuardMediaContinuationTest passed.
- Android shared code, TV and desktop compilation passed.
- Android Preview build 88 is being prepared for physical Store regression verification. No updated Core deployment yet.

Remaining before calling the user request complete:
- Verify/fix the actual Store tap issue on the phone (controller state retention alone is not proof of root cause).
- Code-only initial pairing must authenticate the server without an extra key field; do not replace this with blind trust of discovery/link-info. QR is implemented, secure code-only UX is not.
- Automatic Guard enrollment during the streamlined pairing flow remains to be connected; existing explicit enrollment remains.
- Separate downloadable/local restoration-file backup from live profile sync; current legacy remote archive controls have not been redesigned completely.
- Physical end-to-end QR connection + sync and deployment of matched Core/Box builds.

Final build checkpoint: Android Preview build 88 assembled successfully (including release lint and R8), saved under AuraReleases/AuraBox/build88 and signature-verified. The Galaxy disconnected before installation; no installation occurred. A current wireless debugging address/port is pending from the user. Core server integration binary built under AuraReleases/AuraCore/integration-2026-12-06; no production Core replacement occurred. Full Core and targeted Box tests were rerun after QR additions and passed.


## Touch and QR checkpoint

- Physical input diagnostics in temporary build 89 showed continuous AuraStore content disposal/recreation. A real press/release UI regression test reproduces cancellation when the store is refreshed while a press is held.
- The previous key(store) implementation fails that test (Installed remains dark). Removing the store-identity key makes it pass (Installed becomes orange), preserving active click gestures and remembered UI across refreshes. Parent profile changes already recreate the profile UI.
- Build 90 removes diagnostic logging, uses an embedded ZXing scanner with actual Android camera permission, and moves QR status/errors to the top of the form. Google Code Scanner dependency is removed.
- Targeted Store touch, Store data, QR, manual sync and Guard tests plus desktop/Android/TV compilation pass. Build 90 APK assembly and release lint pass; signature verified; installed on SM-S948B user 0 and launched. Physical touch confirmation requested.
- Core 43 is now installed and health-verified with Jarvis running in DRY_RUN. Live pairing endpoint returned a correct local PNG and pinned HTTPS address. Generated short-lived QR expired; regenerate for the next physical scan.
- Core app/data rollback metadata: /tmp/auracore-qr-update.json. Full app archived in AuraReleases/AuraCore/integration-2026-12-06/AuraCore.app.
- New build 90: AuraReleases/AuraBox/build90/AuraBox-Android-Preview-build90.apk.
