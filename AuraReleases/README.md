# AuraReleases

Sist oppdatert 9. desember 2026.

Her ligger ferdige, lokale installasjonsfiler per app. Byggnumrene under viser de nyeste pakkene som er funnet for hver plattform. Installert status viser hva som ble bekreftet ved siste installasjon i denne arbeidsøkten.

| App | Plattform og kanal | Siste pakke | Installert status |
| --- | --- | --- | --- |
| AuraBox | Mac, Apple silicon | [1.1.0 · bygg 104](AuraBox/build104/AuraBox-1.1.0-build104-mac-arm64.dmg) | ARM64-DMG verifisert. Eksisterende Tailscale-noder holdes tilkoblet når nye OAuth-nøkler ikke kan utstedes. |
| AuraBox | Google TV / Android TV Preview | [Bygg 85](AuraBox/AuraOS-TV-preview-build85.apk) | Bekreftet på Google TV Streamer (Popup-tastestyring + medietaster under film) |
| AuraBox | Android Tablet release | [Release build](AuraBox/AuraBox_v1.2.5_AndroidTablet_release.apk) | Verifisert release-bygg med LocalIdentity, UDP Broadcast, ScopeRegistry (CRDT/HLC) og LAN-first fallback. |
| AuraAmp | Android release | [1.3.0 release](AuraAmp/AuraAmp_v1.3.0_Android_release.apk) | Verifisert release-bygg med LocalIdentity, UDP Broadcast, ScopeRegistry (CRDT/HLC) og LAN-first fallback. |
| AuraBox | Windows | [1.1.0 · bygg 71](AuraBox/AuraBox-Setup-1.1.0-build71.exe) | Eldre arkivpakke |
| AuraBox | Linux, CachyOS / Arch, x86-64 | [1.1.0 · bygg 69](AuraBox/aurabox-1.1.0-69-x86_64.pkg.tar.xz) | Eldre arkivpakke |
| AuraAmp | Mac, macOS ARM64 (P1.1) | [Desktop 1.0.8 · P1.1](AuraAmp/AuraAmp-Desktop-1.0.8-macOS-ARM64-p1.1.dmg) | Verifisert DMG-bygg med bundlet `libaura_sdk.dylib` (`arm64`), `libvlc`, `libauraamp-media-keys.dylib`, `auraguard-client`/`keychain` og `auraamp-tailscale`; fysisk oppstart bekreftet (`AuraSdkBridge: isNativeLoaded=true`). |
| AuraAmp | Windows x64 | [1.0.0 release ZIP](AuraAmp/AuraAmp-windows-x64-release-v1.0.0.zip) | Ferdig pakket (Uber-JAR + `Run-AuraAmp.bat`) |
| AuraAmp | Google TV / Android TV (P1.1) | [1.0.1 · bygg 2 (P1.1)](AuraAmp/AuraAmp-AndroidTV-1.0.1-build2-p1.1.apk) | Signert release-APK med bundlet `libaura_sdk.so` + `libjnidispatch.so` (`arm64-v8a`, `armeabi-v7a`) og `zipalign -c -P 16 -v 4` verifisert (`Android Debug`-signatur; fysisk TV-kjøring avventer enhet). |
| AuraAmp | Android (P1.1) | [1.3.7-alpha · bygg 10324 (P1.1)](AuraAmp/AuraAmp-Android-1.3.7-build10324-p1.1.apk) | Signert med `CN=AURA AMP` og oppgradert in-place på Samsung `SM_S948B` (`adb install -r` fra `10323` med bevarte appdata); fysisk kjøring bekreftet (`isNativeLoaded=true`). |
| AuraCore | Mac, Apple silicon | [1.0.42-alpha](AuraCore/1.0.42-alpha/AuraCore-1.0.42-alpha-macOS-AppleSilicon.dmg) | Ferdig pakket 4. desember (også som PKG og ZIP, ny AuraConnect + Matter) |
| AuraCore | Windows x64 | [1.0.42-alpha](AuraCore/1.0.42-alpha/AuraCore-1.0.42-alpha-Windows-x64.zip) | Ferdig pakket 4. desember (`AuraCore.exe` + Matter `node.exe`) |
| AuraCore | Windows ARM64 | [1.0.42-alpha](AuraCore/1.0.42-alpha/AuraCore-1.0.42-alpha-Windows-ARM64.zip) | Ferdig pakket 4. desember (`AuraCore.exe`) |
| AuraRemote | Android, fjernkontroll | [1.0.4 Sonos release](AuraRemote/AuraRemote-android-release-v1.0.4-sonos.apk) | Installert på Galaxy S26 Ultra via ADB 6. desember (AuraCore snapshot sonos:* enhetsvisning + AuraGuard signatur) |
| AuraConnect | Android, fjernkontroll (eldre) | [0.1.0](AuraConnect/AuraConnect-0.1.0-Android.apk) | Erstattet av AuraRemote 1.0.0 |

På Galaxy-en har AuraBox Preview og AuraAmp ulike signaturer, så den lokale AuraAmp-widgeten kan foreløpig ikke lese data mellom appene.

## Nye bygg

Lagre hver ferdige pakke under den aktuelle appen i denne mappen. Behold plattform, kanal og versjon eller byggnummer i filnavnet. Hvis samme versjon bygges på nytt, bruk et nytt byggnummer eller en dato i navnet, slik at tidligere pakker kan finnes igjen. Oppdater tabellen etter verifisering av pakken og eventuell installasjon. Preview- og alpha-pakker er lokale testbygg.
