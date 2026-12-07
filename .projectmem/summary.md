# projectmem - AuraSystems 

_Last updated: 2026-12-07_

## Project purpose
Replace this placeholder with a concise description of what this project does, who it serves, and the main technologies or runtime assumptions.

## Recent issues
- [DONE] #legacy_ba09 Legacy issue: AuraSecurity step 1: close the admin hole, guard logins and pairing; AuraSync on Windows; Windows builds (fixed)
- [DONE] #legacy_649c Legacy issue: AuraConnect: TV remote, photo backup, main profile; fix AuraCore crash at start (fixed)
- [DONE] #legacy_2054 Legacy issue: AuraBox: smart home as the official AuraHome plugin; media keys, My services, AuraCore link fixes (fixed)

## Decisions
- No decisions logged yet.

## Notes
- AuraCore: AuraGuard part two, AuraMediaEngine module, module settings, livelier cards
- AuraPlay: reach the TV through Tailscale away from home
- AuraPlay for films and series; AuraAmp in English with 14 languages
- AuraCore: automations, two-factor login, upload, DNS filter
- AuraCore: DNS new-device alert and router guide, QR code for 2FA, photo sorting
- AuraCore profile access and TLS key; AuraAmp Desktop project; build number and graph
- builds builds builds
- AuraConnect and Sync v2 beta installed and upgradet
- New feature: feat(jarvis): read build info without go.mod on disk and fix null UI formatting [AuraCompanion/AuraCore/internal/jarvis/agent.go]
- New feature: feat(aura): windows acl/diff fixes, auto auraguard/tailscale, and release workflow [AuraAmp/AuraAmp Desktop/desktop/src/main/kotlin/no/aura/amp/desktop/Main.kt]

## Key files
- `AuraCompanion/AuraCore/internal/web/server.go`
- `AuraCompanion/AuraCore/internal/web/ui/app.js`
- `AuraCompanion/AuraCore/internal/web/ui/i18n.js`
- `AuraCompanion/AuraCore/internal/config/config.go`
- `AuraCompanion/AuraCore/internal/web/ui/app.css`
- `AuraBox/shared/src/commonMain/kotlin/no/aura/box/jvm/JvmExtensions.kt`
- `AuraCompanion/AuraCore/cmd/auracore/main.go`
- `AuraCompanion/AuraCore/internal/web/core.go`
- `AuraCompanion/AuraCore/RESTRUCTURE-PLAN.md`
- `AuraBox/corelink/src/no/aura/corelink/AuraCoreClient.kt`
- `AuraBox/tv/src/main/java/no/aura/launcher/MainActivity.kt`
- `AuraAmp/android/AURA_AMP_v1.3.0_Android/app/src/main/java/com/aura/amp/ui/screens/MainScreen.kt`
- `AuraConnect/core/src/commonMain/kotlin/no/aura/cortex/Coretex.kt`
- `AuraBox/shared/src/commonMain/kotlin/no/aura/box/App.kt`
- `AuraCompanion/AuraCore/internal/web/backup.go`
- `AuraBox/tv/src/main/java/no/aura/launcher/Profiles.kt`
- `AuraBox/shared/src/commonMain/kotlin/no/aura/box/Platform.kt`
- `AuraCompanion/AuraCore/internal/web/security_page.go`
- `AuraAmp/android/AURA_AMP_v1.3.0_Android/app/src/main/java/com/aura/amp/repository/AuraSyncManager.kt`
- `AuraCompanion/AuraCore/internal/web/core_test.go`

## Open questions
- None logged yet.
