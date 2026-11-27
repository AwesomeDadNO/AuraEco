# Navigation and Sportmonks Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Stabilize detail navigation, connect AuraAmp content to its mini player, and show real Sportmonks football data.

**Architecture:** Keep focus behavior local to the existing Compose screens. Reuse the encrypted football settings and API parser, with a debug-only token supplied from git-ignored local configuration.

**Tech Stack:** Kotlin, Jetpack Compose for TV, Android Keystore, Sportmonks Football API v3.

**Spec:** `docs/superpowers/specs/2026-11-20-navigation-sports-design.md`

## Global Constraints

- No API token in tracked source or logs.
- Emulator-only installation.

## Review Focus

- Moving between hero buttons must not issue repeated vertical scroll requests.
- Music cards must have a deterministic down target even when rows change.
- Missing or invalid Sportmonks data must retain a usable empty/error state.
- Current scores must map to the correct home and away participants.
- A manually entered token must continue to override the bundled debug token.

---

### Task 1: Detail hero focus

**Files:** `TitleDetails.kt`, `NavigationBehaviorTest.kt`

- [ ] Add a failing test for focus entering versus moving within a group.
- [ ] Add the smallest focus-entry gate and attach it to the action row.
- [ ] Verify the test and remote navigation in the emulator.

### Task 2: Amp mini-player route

**Files:** `AmpPage.kt`

- [ ] Give cards a shared down-focus target.
- [ ] Make “Åpne spiller” the mini-player entry target.
- [ ] Verify remote traversal from music content to the mini player.

### Task 3: Sportmonks live data

**Files:** `build.gradle.kts`, `Football.kt`, `FootballParsingTest.kt`, `local.properties`

- [ ] Add parser tests for participants, current scores, and match state.
- [ ] Expose the git-ignored debug token through BuildConfig and seed encrypted storage.
- [ ] Verify today's fixture response, build, launch AuraSports, and confirm demo mode is absent.

### Task 4: Final verification

- [ ] Run all unit tests and assemble the debug APK.
- [ ] Install only on `emulator-5554` and inspect all three flows at 1080p.

