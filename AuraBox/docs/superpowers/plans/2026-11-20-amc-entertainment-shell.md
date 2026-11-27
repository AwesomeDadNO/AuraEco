# AMC and Entertainment Shell Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Connect AuraOS/AuraAmp to AuraMusic Companion and align navigation, home hero and playback controls with the supplied references.

**Architecture:** Extend AMC's existing discovery and pairing with an authenticated music-device API. Add an isolated Android AMC client/repository and feed its data into AuraAmp, while the shell and player UI share focused TV-safe primitives.

**Tech Stack:** Go `net/http`, Kotlin, Jetpack Compose for TV, Media3, encrypted preferences, JUnit.

**Spec:** `docs/superpowers/specs/2026-11-20-amc-entertainment-shell-design.md`

## Global Constraints

- Test first for every behavior change.
- Never compile API keys or device tokens into the APK and never log them.
- Install only on `emulator-5554` at 1920×1080.
- Preserve the user's existing uncommitted and untracked work.

## Review Focus

- Expired/removed AMC token returns to a clear unpaired state without losing the server address.
- Malformed discovery responses and unreachable servers cannot crash Settings.
- Range requests cannot escape the configured music directory.
- A failed provider or download request remains retryable.
- D-pad focus always has a deterministic route back from player controls and expanded hero cards.

---

### Task 1: Close release blockers from the sports/home review

**Files:**
- Modify: `app/build.gradle.kts`
- Modify: `app/src/main/java/no/aura/launcher/Football.kt`
- Modify: `app/src/main/java/no/aura/launcher/Viewing.kt`
- Modify: `app/src/main/java/no/aura/launcher/EntertainmentPages.kt`
- Test: `app/src/test/java/no/aura/launcher/*Test.kt`

**Interfaces:**
- Produces: secure runtime Sportmonks configuration, paginated/retryable provider data, deterministic favorite selection and cross-source continue identity.

- [ ] Write failing tests for pagination merging, retryable failures, deterministic favorite ties and normalized continue identity.
- [ ] Run focused tests and confirm expected failures.
- [ ] Remove BuildConfig token seeding, implement pagination/retry and data-selection fixes.
- [ ] Run focused and full Kotlin tests.

### Task 2: AMC authenticated music API

**Files:**
- Create: `../AMC/internal/library/library.go`
- Create: `../AMC/internal/library/library_test.go`
- Create: `../AMC/internal/web/music.go`
- Create: `../AMC/internal/web/music_test.go`
- Modify: `../AMC/internal/web/server.go`

**Interfaces:**
- Produces: `GET /api/music/library`, `GET /api/music/search`, `GET /api/music/tracks/{id}/stream`, `POST /api/music/downloads`, `GET /api/music/downloads`.

- [ ] Write failing Go tests for authenticated listing/search, opaque IDs, range streaming and download status.
- [ ] Run focused Go tests and confirm expected failures.
- [ ] Implement index, handlers and safe streaming under configured music directory.
- [ ] Implement queued download state against available AMC acquisition capability, with an explicit unavailable result when none is configured.
- [ ] Run `go test ./...`.

### Task 3: AuraOS AMC discovery, pairing and persistence

**Files:**
- Create: `app/src/main/java/no/aura/launcher/AmcClient.kt`
- Create: `app/src/main/java/no/aura/launcher/AmcSettings.kt`
- Modify: `app/src/main/java/no/aura/launcher/SettingsPage.kt`
- Modify: `app/src/main/java/no/aura/launcher/AmpConnectionSettings.kt`
- Test: `app/src/test/java/no/aura/launcher/AmcClientTest.kt`

**Interfaces:**
- Consumes: AMC Task 2 device API and existing `AURA-HERE` SERVER discovery.
- Produces: encrypted paired server state and observable AMC library/search/download operations.

- [ ] Write failing tests for discovery parsing, JSON mapping and unpaired responses.
- [ ] Run focused tests and confirm expected failures.
- [ ] Implement client, secure store and pairing UI under AuraConnect settings.
- [ ] Run focused and full Kotlin tests.

### Task 4: AuraAmp server library and discovery

**Files:**
- Modify: `app/src/main/java/no/aura/launcher/AmpConnections.kt`
- Modify: `app/src/main/java/no/aura/launcher/AmpPage.kt`
- Modify: `app/src/main/java/no/aura/launcher/AmpPlayer.kt`
- Test: `app/src/test/java/no/aura/launcher/AmcAmpMappingTest.kt`

**Interfaces:**
- Consumes: Task 3 AMC repository.
- Produces: AMC rows in AuraAmp, playable stream URLs and server-side download actions/status.

- [ ] Write failing mapping/state tests.
- [ ] Run focused tests and confirm expected failures.
- [ ] Add AMC library/search/download surfaces and Media3 playback mapping.
- [ ] Run focused and full Kotlin tests.

### Task 5: Content navigation, focus hero and shared player strip

**Files:**
- Modify: `app/src/main/java/no/aura/launcher/MainActivity.kt`
- Modify: `app/src/main/java/no/aura/launcher/EntertainmentPages.kt`
- Modify: `app/src/main/java/no/aura/launcher/VideoControls.kt`
- Modify: `app/src/main/java/no/aura/launcher/AmpPlayerUi.kt`
- Modify: `app/src/main/java/no/aura/launcher/AmpPage.kt`
- Test: `app/src/test/java/no/aura/launcher/*Navigation*Test.kt`

**Interfaces:**
- Produces: requested rail taxonomy, focus-expanding TMDB hero and shared compact playback presentation.

- [ ] Write failing state-model tests for menu order, focus expansion and deterministic player return focus.
- [ ] Run focused tests and confirm expected failures.
- [ ] Implement menu, hero and player UI using 10 px control radii and motion without background focus boxes.
- [ ] Run focused and full Kotlin tests.

### Task 6: Emulator verification

**Files:**
- Modify: `.superpowers/sdd/2026-11-20-amc-entertainment-shell/progress.md`

**Interfaces:**
- Consumes: Tasks 1–5.
- Produces: verified 1080p emulator build only.

- [ ] Run `go test ./...` in AMC.
- [ ] Run Android unit tests and assemble debug.
- [ ] Inspect the APK to prove the Sportmonks key and AMC tokens are absent.
- [ ] Install only on `emulator-5554`, verify 1920×1080, and exercise D-pad routes, AMC settings, music playback/search/download and video/audio controls.
