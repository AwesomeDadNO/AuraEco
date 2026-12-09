# Aura Systems — Project Status

**Last updated:** 2026-12-09  
**Release target:** Aura V1 Production Release Candidate 2 (RC2)  
**Active feature branch:** `feat/auraserver-rc2-jarvis-matter-acceptance`  
**SQLite schema version:** `V6` (`v6_direct_matter_and_jarvis_installer`)

## Subsystem & Crate Verification Matrix

| Component | Scope / Responsibility | Status | Verification Evidence | Pending Verification |
| :--- | :--- | :--- | :--- | :--- |
| `AuraServer/crates/aura-core` | Runtime bootstrap, TLS/HTTP wiring, service lifecycle | Operational (RC2) | Compiles, release build, live isolated HTTPS E2E | Long-run soak & code signing |
| `AuraServer/crates/aura-db` | SQLite WAL persistence, `V1`–`V6` transactional migrations | Operational (RC2) | Unit/integration tests, fresh DB `V1`–`V6` live run | — |
| `AuraServer/crates/aura-guard` | Argon2id, SHA-256 tokens, P-256 ECDH/ECDSA, X.509 CA/cert renewal, `LocalSecretVault` | Operational (RC2) | Unit tests, `production_readiness_suite.rs`, live HTTPS E2E | Physical client P-256 pin check |
| `AuraServer/crates/aura-connect` | 6-digit/QR pairing (600s TTL), device trust/revocation, mDNS, SSE event bus, remote playback | Operational (RC2) | Unit/contract tests, live HTTPS E2E | Real `AuraAmp` & `AuraBox` device test |
| `AuraServer/crates/aura-sync` | Profile-isolated delta sync, snapshots, deletion tombstones, conflict resolution | Operational (RC2) | Unit tests, `production_readiness_suite.rs` | Multi-device physical sync |
| `AuraServer/crates/aura-media` | Recursive disk scan, MusicBrainz enrichment, TMDB matching & local poster caching, grouped Series/Season/Episode & Artist/Album/Track browsing, Genre/Year filtering | Operational (RC2) | Unit tests, manual acceptance passed, TMDB genre/privacy unit test, live `/api/media/overview` verified against existing 12-item DB (`All`, `Movies`, `Music Videos`, `Music`, `Needs Review`) | Large-library benchmark |
| `AuraServer/crates/aura-backup` | Encrypted `AURABAK1` (Gzip + AES-256-GCM) snapshots, preview, restore | Operational (RC2) | Unit tests, automatic post-pairing & pre-patch trigger | — |
| `AuraServer/crates/aura-jarvis` | Authoritative runtime status, model wizard, Apple Metal/`llama-server` supervisor, automatic model restart restoration, live SSE & chat inference | Operational (RC2) | Verified live on Apple M2 host: `llama-server` v1.1.1 + `Qwen2.5-1.5B-Instruct-Q4_K_M.gguf` (`-ngl 99`) auto-restored on restart; `/api/guard/status`, `/api/health`, `/api/settings`, `/api/v1/jarvis/status`, and live `/api/v1/jarvis/chat` all report `Ready (Apple Metal)` | Optional 7B GGUF model benchmark |
| `AuraServer/crates/aura-smarthub` + `AuraServer/matter` | Direct Matter (`@project-chip/matter.js` `0.18.1`) + optional Home Assistant REST/WS | Operational (RC2) | Unit tests, live `ServerNode` virtual light commissioning + `brightness: 75` + Multi-Admin + removal + mDNS scan | Physical Thread/Wi-Fi Matter hardware commissioning |
| `AuraServer/crates/aura-sdk` | Shared protocol client, C-ABI (`aura_sdk.h`), Swift & Kotlin JNA bindings | RC2 Foundation | 8 frozen `AuraAmp` V1 golden fixture tests, `/usr/bin/swiftc` smoke test | Kotlin compile (Android SDK/NDK not installed in dev env) |
| `AuraServer/crates/aura-web` | Axum transport, auth middleware, bounded `Range` (`206`), web dashboard (`index.html`), onboarding, Aura Design System | Operational (RC2) | Integration suites + live HTTPS E2E + official radial gradient theme verified | — |
| `AuraAmp` / `AuraBox` | Mobile & Google TV clients (unmodified during AuraServer RC2) | Contract Frozen (V1) | 8 golden JSON fixtures in `AuraServer/docs/fixtures/auraamp_v1/` | Physical Android & Google TV E2E test |

## Remaining Blockers Before GA Release

1. **Physical Matter Hardware Verification:** Commissioning and controlling real Matter-over-Wi-Fi / Matter-over-Thread devices and validating Thread Border Router credential provisioning against physical hardware.
2. **Physical `AuraAmp` & `AuraBox` Client E2E Run:** Executing pairing, P-256 challenge/cert renewal, SSE, remote playback, sync, and `Range` audio/video streaming from real Android & Google TV builds against `AuraServer` RC2.
3. **Host AI Model Download & Benchmark:** Admin-triggered download of `qwen2.5-7b-q4_k_m` + `llama.cpp` Metal runtime and measuring real token/s throughput under concurrent media streaming.
4. **Release Signing & Toolchains:** Apple Developer ID / Windows Authenticode signing certificates and Android SDK/NDK for Kotlin JNA verification.
