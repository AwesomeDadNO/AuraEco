# Sports, Library and AMC Search Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Repair AuraSports configuration, simplify the content shell, and integrate AuraAmp with AMC's combined search, downloads and live events.

**Architecture:** Existing Compose destinations remain the shell. Fixed media types flow into `VideoLibrary`; home composes Continue Watching with `SportsWidget`; `AmcConnection` owns AMC HTTP/SSE state consumed by `AmpPage`.

**Tech Stack:** Kotlin, Jetpack Compose for TV, Android Keystore, OkHttp SSE, JUnit, Go AMC API.

**Spec:** `docs/superpowers/specs/2026-11-20-sports-library-amc-search-design.md`

## Global Constraints

- Do not install on any device.
- Do not commit or log credentials.
- Preserve existing watchlist and AMC pairing data.

## Review Focus

- Missing Sportmonks token must produce an actionable state rather than silent empty results.
- Movie and TV destinations must never leak the opposite media type.
- AMC 401 must disconnect cleanly; 409/403/429 download failures must show server errors.
- SSE reconnects must not create duplicate listeners.
- Home must remain navigable when Continue Watching or sport data is absent.

### Task 1: Repair AuraSports credential and search states

**Files:**
- Modify: `app/build.gradle.kts`
- Modify: `app/src/main/java/no/aura/launcher/Football.kt`
- Test: `app/src/test/java/no/aura/launcher/FootballParsingTest.kt`

- [ ] Add failing tests for credential state and search outcomes.
- [ ] Add debug-local bootstrap and explicit missing/error/empty states.
- [ ] Run focused football tests.

### Task 2: Simplify destinations and fixed catalogues

**Files:**
- Modify: `app/src/main/java/no/aura/launcher/MainActivity.kt`
- Modify: `app/src/main/java/no/aura/launcher/VideoLibrary.kt`
- Test: `app/src/test/java/no/aura/launcher/AmpNavigationModelTest.kt`
- Test: `app/src/test/java/no/aura/launcher/VideoLibraryModelTest.kt`

- [ ] Write failing tests for one watchlist and destination media types.
- [ ] Remove Watch Later and pass fixed media type to each catalogue.
- [ ] Run focused navigation/catalogue tests.

### Task 3: Recompose Home

**Files:**
- Modify: `app/src/main/java/no/aura/launcher/MainActivity.kt`
- Modify: `app/src/main/java/no/aura/launcher/EntertainmentPages.kt`
- Test: `app/src/test/java/no/aura/launcher/HomeContentTest.kt`

- [ ] Write failing layout-policy tests.
- [ ] Remove the focused hero shelf and create the combined Continue/Sports section.
- [ ] Run home tests.

### Task 4: Implement AMC combined search, downloads and SSE

**Files:**
- Modify: `app/build.gradle.kts`
- Modify: `app/src/main/java/no/aura/launcher/AmcClient.kt`
- Modify: `app/src/main/java/no/aura/launcher/AmpPage.kt`
- Test: `app/src/test/java/no/aura/launcher/AmcClientTest.kt`

- [ ] Write failing parsers/state-policy tests for status, search, downloads and events.
- [ ] Add OkHttp SSE and authenticated API calls.
- [ ] Present library, albums and songs in AuraAmp search with capability-gated download actions and progress.
- [ ] Run AMC/Amp tests.

### Task 5: Verify without installation

**Files:** none

- [ ] Run all Android unit tests and assemble the debug APK.
- [ ] Run AMC Go tests as contract verification.
- [ ] Confirm no installation command was run and no credential appears in committed source.

