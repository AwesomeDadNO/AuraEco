# AuraAmp Desktop

Kotlin Multiplatform + Compose Multiplatform (Desktop & TV-klar) grunnmur for **AuraAmp** med den rammeløse 4-soners arkitekturen:

1. **Venstre ikon-rail (`AuraNavigationRail`)** – `68dp` bred, rammeløs over bakgrunnsgradienten med AuraAmp-emblem i `#FF7A00`, brukeravatar og rene linjeikoner. På TV nås railen kun ved `VENSTRE` helt ut til kanten.
2. **Topp-bar med kontekst-kort (`ContextHeaderRow`)** – `< >`-piler på Desktop (skjules på TV) og flate `#322D2A`-kort for *Artist*, *Spilleliste*, *RemotePlay* og *AuraCore • Tailscale* med `3dp` `#FF7A00`-indikator i bunnen av aktivt kort.
3. **Dynamisk hovedflate (`ArtistShowcaseScreen`, `SessionQueueScreen`, `ServerDeviceScreen`)** – sømløst alpha-maskert artistportrett uten rammer (Modus A) og fullbredde sporliste med `#FF7A00`-fremdriftslinje direkte som skillelinje under aktivt spor (Modus B).
4. **Bunn-dock (`PlayerBottomBar`)** – forankret helt nederst i `#0D0D0F` / `#1E1B1A` med albumcover, vår sirkulære `ScrobblerPlayButton` (hvit play/pause + `#FF7A00`-fremdriftsring), tidslinje og Sonos/DAC-utgangsvelger.

## Kjøre appen

```bash
./gradlew :desktop:run
```

## Rendre skjermbilder (off-screen snapshot)

```bash
./gradlew :desktop:snapshot
```
