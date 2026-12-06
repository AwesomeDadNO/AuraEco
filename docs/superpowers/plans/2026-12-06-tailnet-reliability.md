# Tailscale reliability and connection visibility

User requests: fix 429 on Wi-Fi and failure on 5G; retain MagicDNS; show active route, tailnet URL and local URL.

Evidence: Core is up with MagicDNS auracore.tail6f1818.ts.net. Tailnet join applies a 2-minute key-mint cooldown even after failure. UI and startup both independently request a key. Existing helper clears the auth key after a failed join and considers a saved address configured. Guard routes match exact saved home URL; older HTTP home mappings do not match pinned HTTPS Guard origins.

Implementation: serialize auto/manual connection attempts; resume a configured helper before asking Core for a key; retain encrypted pending key until successful join. Make helper startup cancellation close its child, return bounded safe diagnostics, and match protected origins to the same original Core host for legacy HTTP mappings while retaining TLS name/pin. Keep server key limits, add Retry-After and coalesce/reuse client grants while preserving server cooldown. Expose saved MagicDNS/local URL and actual successful transport (not just helper process status). Render a compact status section with both URLs and no keys or loopback relay addresses. Cover these cases with targeted tests, build/install next phone/Core versions, and verify local access. Physical 5G test requires USB or user-run test because wireless ADB drops when Wi-Fi is disabled.

## Verified findings and gate
- Core MagicDNS is `auracore.tail6f1818.ts.net`; OAuth token check succeeds.
- Actual registration failed with Tailscale message `not found` (logged at 13:56:49). Successful token generation does not prove key-creation permission.
- Failed mint attempts incorrectly received the same two-minute cooldown as successful keys. Core47 retains five-second anti-spam delay after failure, preserves successful-key cooldown, logs HTTP status and returns Retry-After.
- Existing phone OS resolver could not resolve the Core MagicDNS name in a direct shell test. Do not call cellular access verified.
- Build92 installed; UI confirmed Local route. Paired state was retained; the screen was in the replace-pairing form and Cancel restored it.
- Build93 adds settings-owned refresh of authenticated connection details, independent of background lifecycle, plus clearer provisioning error.
- Auto-review rejected a direct diagnostic using stored OAuth credentials to call Tailscale and create/delete a short-lived auth key. Do not retry indirectly. Explicit user approval is needed for that diagnostic; normal local work continues.

## Final installed checkpoint
- Core47 installed and healthy; Jarvis running DRY_RUN. Release: AuraReleases/AuraCore/integration-2026-12-06-tailnet-retry. Backup metadata `/tmp/auracore47-update.json`.
- Box93 installed on Galaxy user0 and package versionCode93 verified; release AuraReleases/AuraBox/build93. Focused desktop tests, native relay tests, Android/TV/desktop compilation passed.
- Direct external credential probe remains blocked by approval review. Ask explicit user approval to use stored OAuth credentials against Tailscale and create/delete one short-lived diagnostic key. Do not bypass indirectly.
- Do not report cellular connectivity fixed or tested. MagicDNS shell lookup on phone failed; device provisioning returned not found. Final URLs/status implementation and retry corrections installed.

## Latest checkpoint: Box94 / Core47
- Box94 installed and versionCode94 confirmed. The trusted MagicDNS URL display regression is green: display validation is separate from strict HTTP transport validation. Final physical settings snapshot was not visible; do not claim a physical address-field verification.
- Core47 installed, healthy, Jarvis DRY_RUN. Actual recorded provisioning error is HTTP404 `not found`.
- No cellular check was executed, and no external diagnostic key was created. The requested direct credential probe was rejected by automatic approval review; explicitly ask user permission before retrying that probe, not through a workaround.
- Releases: AuraReleases/AuraBox/build94 and AuraReleases/AuraCore/integration-2026-12-06-tailnet-retry. Box92/93 and Core45 were intermediate installed builds during diagnosis.

## Read-only tag verification
- Live Core configuration uses exact `tag:aurabox`; deviceTag() passes the configured full string unchanged and Mint sends it in capabilities.devices.create.tags. Core does not add a second tag prefix.
- Tailscale console JSON policy contains tagOwners `tag:aurabox: [autogroup:admin]`; saved policy view has no pending changes.
- The visible OAuth credential has `auth_keys` scope and exact `tag:aurabox`. Its public client ID matches Core's configured client ID (compared without printing secrets).
- User changed credential permissions during inspection. Existing DeviceKeys tokens are cached until expiry; Mint clears cache on 401/403, not 404. A stale token after permission edits is a possible next cause, not verified.
- No access rules, scopes, tags or credentials were changed by the agent. No external diagnostic key was created.

## New product tag requirement
Use tag:auracore for Core itself; client apps use tag:aurabox, tag:auraamp, tag:aurahome, tag:auraremote. User supplied matching tagOwners entries, all owned by autogroup:admin. Current backend still uses one global DeviceTag. Add explicit application identity to paired-device metadata; keep application selection server-owned/validated, never accept an arbitrary requested tag. Existing desktop/mobile/TV hardware type is insufficient to distinguish products. Preserve this work alongside active phone connectivity diagnosis.

## Active diagnostic state
Local non-optimized Preview build95 installed with Android debugging disabled and transport security unchanged. It exposes key-redacted native Tailscale errors. Current owner-user UI shows no saved Core pairing; no credentials were deleted by the agent. Investigating secure-storage loading before asking for re-pairing. Build96 adds non-secret storage failure classification only; no secret values logged.

## Latest checkpoint — Android root cause fixed and per-app client tags
- Exact native error from Box96: tsnet.Up / route ip+net / netlinkrib permission denied. Tailscale v1.104.7 documents feature/androidbin as the upstream opt-in for raw Android app executables. Android-specific helper source is included by both Android ABI builds, not macOS.
- Box97 registered the actual Galaxy client on Tailscale; Core API reported AuraBox phone online. A stale saved key was rejected once, then normal app registration succeeded. No unused diagnostic key was created.
- Box98 installed (versionCode98 verified, DEBUGGABLE flag absent). It keeps upstream Android DNS rather than stale Wi-Fi DNS and removes temporary secure-storage logs. Non-optimized local validation Preview, not official release candidate.
- Core48 installed and healthy, Jarvis DRY_RUN running. Full Core tests/vet and targeted new tests pass. New pairing metadata separates Application from hardware Type. Four supported client products select their own tags; Core tag is reserved from client assignment/removal. Existing Core Tailscale node identity was not retagged externally.
- AuraAmp desktop/shared JVM and mobile pairing payloads now include application=auraamp; both compile checks passed. No new AuraAmp package was installed. AuraHome/AuraRemote identifiers reserved; no unstarted apps built.
- User five-tag tagOwners fragment saved at docs/tailscale/application-tag-owners.hujson. External policy/OAuth allowed-tag list was not changed by the agent. OAuth must authorize each requested product tag in addition to API write scopes.
- A missing home import in another actor's homemodule.go Tuya change blocked Core tests; only the missing import was added to preserve that work and allow compilation.
- Final phone state locked (mDreamingLockscreen=true). Request to unlock and leave Core settings open is pending. Actual guarded API route and cellular end-to-end test still pending; do not report 5G working yet.
- Releases: AuraReleases/AuraBox/build98-validation and AuraReleases/AuraCore/integration-2026-12-06-application-tags. Core48 backup/install metadata /tmp/auracore48-update.json.

## Latest physical check after user unlocked phone
- Box98 displayed Connection: Tailscale, Local URL https://192.168.10.90:8990, and Tailscale URL http://auracore.tail6f1818.ts.net.
- A fresh Check connection completed with AuraGuard-confirmed reply over Tailscale, after clearing the previous status. Actual guarded API path is now physically verified.
- Two attempted shell-driven cellular checks did not establish disabled Wi-Fi. The second recorded cmd wifi status at 3/8/14 seconds; all said Wifi is enabled. No cellular success claim is justified. Wi-Fi was verified enabled afterward.
- User was asked to turn off Wi-Fi manually, keep mobile data on, press Check connection and report the response. Await this result; no additional app installation is required before that manual check.

### Build 99: Wi-Fi to cellular recovery
- User confirmed build 98 still cannot reach Core on 5G. No cellular success claimed.
- Added physical-network callbacks on Android, debounced restart using the saved tsnet identity. No new device grant or credential deletion.
- Resume the helper before protected requests and before querying Core connection metadata, removing the dependency on reachable LAN during recovery.
- Connection status no longer reports a dead helper as connected.
- TailnetHelperTest and CoreGuardRoutingTest passed; Android package and TV compilation validation in progress. Real cellular retest required.

### User verification and AuraLibrary repair
- User confirmed build 99 works on 5G.
- User reports AuraLibrary displays No playable source. Found the guarded route allowlist omitted GET /api/v1/media/files/{id}, which home/music video details require.
- Regression test reproduced denial before fix. Added only validated read admission; mutation/traversal tests remain denied. liveguard/web tests and vet passed.
- Core 49 installed, health verified and Jarvis retained in DRY_RUN. Phone playback retest pending. Release artifacts: AuraReleases/AuraCore/integration-2026-12-06-library-playback.
