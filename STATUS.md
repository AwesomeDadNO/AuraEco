# Aura Systems — Project Status

**Last updated:** 2026-12-09  
**Release target:** Aura V1 Production Release Candidate 2 (RC2) — **BASELINE LOCKED (`AuraAmp` V1 Integration Baseline)**  
**Baseline commit:** `e38212085a684a85d30f09902ca8af595cf75c79`  
**Active feature branch:** `feat/auraserver-rc2-jarvis-matter-acceptance` (PR #1 — open, awaiting product owner merge approval)  
**SQLite schema version:** `V6` (`v6_direct_matter_and_jarvis_installer`)

## Physical Acceptance Testing Status (Product Owner Sign-Off)

- **Physical Acceptance Retest:** **PASSED (8/8 retest criteria passed)** on macOS ARM64 (Apple M2, 16 GB RAM, Apple Metal) at baseline commit `e38212085a684a85d30f09902ca8af595cf75c79`.
- **Verified Capabilities:**
  1. Server bootstrap, onboarding, authentication, and web navigation.
  2. Aura Design System original color tokens and radial spotlight card gradients across all AuraWeb panels.
  3. Media Library restoration and rendering against existing SQLite database (`All`, `Movies`, `Music Videos`, `Music`, `Needs Review`, and `Recently Added`) without database reset or rescan.
  4. Media scanning, metadata display, search, sorting, filtering, playback, seeking, and external storage support.
  5. Authoritative Jarvis runtime status (`Ready (Apple Metal)`) unified across AuraGuard, Overview, Health, Settings, and Jarvis dashboard.
  6. Automatic Jarvis model discovery and `llama-server` (`-ngl 99`) restoration across server restarts.
  7. Live Jarvis conversational SSE inference with concurrent HTTP `Range` music playback.
  8. Direct Matter controller sidecar supervision (`@project-chip/matter.js` `0.18.1`) and SmartHub integration.

## Subsystem & Crate Verification Matrix

| Component | Scope / Responsibility | Status | Verification Evidence | Outstanding Tasks |
| :--- | :--- | :--- | :--- | :--- |
| `AuraServer/crates/aura-core` | Runtime bootstrap, TLS/HTTP wiring, service lifecycle | Baseline Locked (RC2) | Physical acceptance 8/8 passed, release build, live HTTPS E2E | Long-run soak & code signing |
| `AuraServer/crates/aura-db` | SQLite WAL persistence, `V1`–`V6` transactional migrations | Baseline Locked (RC2) | Unit/integration tests, live populated SQLite DB verified | — |
| `AuraServer/crates/aura-guard` | Argon2id, SHA-256 tokens, P-256 ECDH/ECDSA, X.509 CA/cert renewal, `LocalSecretVault` | Baseline Locked (RC2) | Unit tests, `production_readiness_suite.rs`, physical acceptance | Physical client P-256 pin check & advanced Jarvis security verification |
| `AuraServer/crates/aura-connect` | 6-digit/QR pairing (600s TTL), device trust/revocation, mDNS, SSE event bus, remote playback, Mode A read-only host Tailscale detection & Mode B independent `tsnet` managed node supervisor (`tsnet-helper`) | Baseline Locked (RC2) | Unit/contract tests (`test_tailscale_vault_key_sealing_and_tsnet_lifecycle`), live `aura-tsnet-helper` control-plane handshake & lifecycle endpoints (`/api/v1/tailscale/{status,connect,disconnect,remove}`) verified | Fresh Auth Key registration & second-device tailnet media streaming verification |
| `AuraServer/crates/aura-sync` | Profile-isolated delta sync, snapshots, deletion tombstones, conflict resolution | Baseline Locked (RC2) | Unit tests, `production_readiness_suite.rs` | Multi-device physical sync |
| `AuraServer/crates/aura-media` | Recursive disk scan, MusicBrainz enrichment, TMDB matching & local poster caching, grouped Series/Season/Episode & Artist/Album/Track browsing, Genre/Year filtering | Baseline Locked (RC2) | Unit tests, physical acceptance 8/8 passed against existing 12-item DB (`All`, `Movies`, `Music Videos`, `Music`, `Needs Review`) | Full-library Auto Discovery & live TMDB verification at scale |
| `AuraServer/crates/aura-backup` | Encrypted `AURABAK1` (Gzip + AES-256-GCM) snapshots, preview, restore | Baseline Locked (RC2) | Unit tests, automatic post-pairing & pre-patch trigger | — |
| `AuraServer/crates/aura-jarvis` | Authoritative runtime status, model wizard, Apple Metal/`llama-server` supervisor, automatic model restart restoration, live SSE & chat inference | Baseline Locked (RC2) | Physical acceptance passed on Apple M2 host (`llama-server` + `Qwen2.5-1.5B-Instruct-Q4_K_M.gguf` `-ngl 99` auto-restored; unified `Ready (Apple Metal)` across all views) | Advanced Jarvis security verification & 7B model benchmark |
| `AuraServer/crates/aura-smarthub` + `AuraServer/matter` | Direct Matter (`@project-chip/matter.js` `0.18.1`) + optional Home Assistant REST/WS | Baseline Locked (RC2) | Unit tests, live `ServerNode` virtual light commissioning + `brightness: 75` + Multi-Admin + removal + mDNS scan | Physical Matter hardware testing (Thread/Wi-Fi devices) |
| `AuraServer/crates/aura-sdk` | Shared protocol client, C-ABI (`aura_sdk.h`), Swift & Kotlin JNA bindings | Baseline Locked (RC2) | 8 frozen `AuraAmp` V1 golden fixture tests, `/usr/bin/swiftc` smoke test | `AuraAmp` V1 client integration & Kotlin Android NDK compile |
| `AuraServer/crates/aura-web` | Axum transport, auth middleware, bounded `Range` (`206`), web dashboard (`index.html`), onboarding, Aura Design System | Baseline Locked (RC2) | Physical acceptance 8/8 passed, integration suites, official radial gradient theme verified | — |
| `AuraAmp` / `AuraBox` | Mobile & Google TV clients (next phase: `AuraAmp` V1 integration against locked RC2 baseline) | Ready for V1 Integration | 8 golden JSON fixtures in `AuraServer/docs/fixtures/auraamp_v1/` | Physical `AuraAmp` V1 & `AuraBox` E2E integration |

## Outstanding Tasks (Post-RC2 Baseline Lock)

1. **Tailscale Verification:** End-to-end physical verification of Tailscale Mode A/Mode B managed-node remote connectivity and incoming authenticated Aura client sessions.
2. **Full-Library Auto Discovery:** Large-library mixed-media scan verification across multi-folder Movies, TV Series, Music, Music Videos, Home Videos, and Needs Review datasets.
3. **TMDB Verification:** Live multi-title TMDB API key matching, poster/backdrop caching, and season/episode metadata enrichment across a full video library.
4. **Physical Matter Testing:** Commissioning and controlling physical Matter-over-Wi-Fi and Matter-over-Thread hardware devices and Thread Border Router credential provisioning.
5. **Advanced Jarvis Security Verification:** End-to-end verification of Jarvis anomaly detection, autonomous threat remediation playbooks, rollback safety, and larger quantized model (`7B–8B`) benchmarking.
6. **AuraAmp V1 Integration:** Integrating and verifying `AuraAmp` V1 against the locked `AuraServer` RC2 baseline (`e38212085a684a85d30f09902ca8af595cf75c79`).
