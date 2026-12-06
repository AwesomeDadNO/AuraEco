# Automatic AuraGuard and Tailscale preference

> Execute inline with focused tests. User explicitly authorized automatic work; preserve unrelated working-tree changes and iOS deferral.

## Required behavior
- A trusted Core connection automatically enrolls/enables AuraGuard; remove manual offer-paste UI.
- One per-connection switch records explicit enable/disable intent. Default on. Activation failure is visible, never reported as protected and never causes a silent plaintext/legacy downgrade.
- Prefer embedded Tailscale when Core advertises that it is configured for devices. Keep pinned local HTTPS / local AuraGuard as fallback. If Core has no usable Tailscale configuration, use local only.
- Existing profile grants, device revocation, PQ TLS, hardware signing and client-certificate verification remain enforced on both network paths.

## Design decisions
- Core starts private-address Guard device/pairing listeners by default. Explicit CLI overrides remain available; do not widen to wildcard/public interfaces.
- Add device-authenticated security status and self-enrollment endpoints. Offers are delivered only to the authenticated device over protected transport, with no caller-selected device ID. Serialize pending offers instead of overwriting another device's ticket.
- Disabling an enrolled Guard identity requires a request through its authenticated Guard connection. Persist the explicit paused policy separately from identities so re-enabling reuses the hardware key. A bearer token cannot disable an enforced Guard connection.
- Tailscale must carry the same end-to-end Guard TLS stream. Add registered Guard listeners to the embedded Core tailnet node; do not proxy them through plain HTTP or relax TLS name/pin checks.
- Extend the client tsnet helper with a backward-compatible protocol-v2 response and loopback TCP routes for advertised Guard ports. Native Guard client receives an optional loopback-only dial target while keeping its original TLS origin/name and server pin.
- Client retries the local Guard endpoint only after a failed routed transport attempt. HTTP authorization errors remain errors; no switch to unguarded transport.

## Implementation/test sequence
1. Core status, authenticated self-offer and protected enable/disable policy endpoints. Tests: missing auth, plaintext refusal, self-only enrollment, missing service error, bearer cannot disable, policy persistence.
2. Default private Guard startup and tailnet listener registration. Tests: no wildcard/public bind; same TLS handler on local/tailnet listeners; revocation unaffected.
3. Native Guard optional loopback dial override. Test strict loopback validation, original TLS identity verification and failed pin rejection through a TCP proxy.
4. Client tsnet helper TCP routing and protocol-v2 response. Tests validate allowed port/host bounds and compatibility with old protocol. Kotlin helper persists advertised ports, starts/restarts safely and exposes routes only for its matched Core.
5. CoreClient automatic enrollment and saved intent, plus bootstrap gating. Tests: automatic setup, explicit off/on, retryable failure, no data fallback before protection, no legacy downgrade after Guard auth failure.
6. UI switch/status and startup coordinator: ensure Guard first, then join Tailscale only when Core reports available; configure Guard TCP routes. Remove clipboard offer entry.
7. Focused and full checks; build next Preview (91 or higher), preserve data, install matching Core and phone builds. User-confirmed build90 touch/QR success is the baseline and must not regress.

## Files to touch
Core: internal/web/guarded_hello.go (+focused security handlers/tests), internal/liveguard/device_http.go and pairing_http.go, internal/network/tailscale.go, cmd/auracore/main.go.
Guard: device_http.go, pairing_http.go, cmd/auraguard-client/main.go (+dial tests).
Connect: src/jvmCommonMain/kotlin/no/aura/connect/guard/AuraGuardEndpoint.kt.
Box: corelink CoreClient/CoreSettings, jvm AuraGuardTransport, TailnetHelper/TailnetLink, JvmExtensions, desktop/packaging/tailscale/main.go (+tests).

## Verification baseline
- Core 43 installed: 1.0.43-alpha+profile-pairing.20261206; Jarvis DRY_RUN running. /tmp/auracore-qr-update.json contains rollback paths.
- Phone Preview build90 installed; user confirmed finger buttons and QR work. Galaxy mDNS adb-R3GL306BN2K-je8BDD._adb-tls-connect._tcp / 192.168.10.182:33873 last seen. Use adb -P 5038 and verify SM-S948B, user0.
- Release root: AuraReleases/<app>/; do not call partial source integration complete.

## Installed checkpoint
- Core 44 installed at `/Applications/AuraCore.app`; private Guard listeners verified on 192.168.10.90:9443/9444. Jarvis health confirmed running/available in DRY_RUN. Fresh app and cold data backup tracked by `/tmp/auracore-auto-update.json`.
- Box Preview 91 installed on Galaxy user0; package versionCode91 confirmed. Automatic enrollment created the phone identity on Core and UI displayed “Beskyttet med AuraGuard.” without offer-paste.
- Core full tests/vet, Guard full tests/vet, Core race tests, real protected policy toggle and routed TLS hostname rejection passed. Box automatic activation/routing/media/AuraStore touch tests passed; desktop/Android/TV compilation and phone/TV packaging succeeded.
- Physical off state was confirmed in app and persisted Core policy. Restore-on verified on Core (no paused devices) and phone (checked switch and protected status). Remote Tailscale physical test was not run.
- Release files and accurate English notes stored in AuraReleases/AuraBox/build91 and AuraReleases/AuraCore/integration-2026-12-06-automatic-guard.
