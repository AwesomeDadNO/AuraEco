# AuraOS v2.0.1 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Erstatte filtertunge videooversikter med stabile heroer og redaksjonelle hyller, samle spillerdesignet og gjøre navigasjon, innstillinger og valgfrie moduler TV-vennlige.

**Architecture:** `Catalog` leverer navngitte hyllemodeller til separate Populært-, Film- og TV-oppsett. En felles hero- og hyllekomponent holder mål og fokus stabile, mens modulpreferanser filtrerer navigasjonen før den tegnes. Eksisterende TMDB-, historikk-, Media3- og medieserverklienter beholdes.

**Tech Stack:** Kotlin, Jetpack Compose, Media3, TMDB, AuraOS medieserverlag, JUnit.

**Spec:** `docs/superpowers/specs/2026-11-20-auraos-v2-0-1-design.md`

## Global Constraints

- Film- og seriekort er 2:3; Fortsett å se, sport og sjangerkort er 16:9.
- Nye og endrede flater bruker 10 dp radius.
- Fokus må aldri endre komponentens mål eller få hero/side til å hoppe.
- Maks 20 titler i Populært/Nytt-hyller og 15 i Film/TV-hyller.
- Medieserver betyr kun Plex, Emby og Jellyfin med video; AMC teller ikke.
- Ingen app installeres automatisk som del av oppdateringen.

## Review Focus

- En modul slås av mens dens side er aktiv: siden går til Home og fokus forblir gyldig.
- En server er lagret, men utilgjengelig: serverikonet og hyllen må ikke blinke av/på under midlertidig lasting.
- En hylle er tom eller feiler: neste hylle får korrekt opp/ned-fokus uten tomt fokusmål.
- Tastaturdialog lukkes med Back: verdien og fokus returnerer til samme innstillingsrad uten layoutendring.
- Hero bytter raskt mellom flere kort: bare siste fokuserte tittel vises etter debounce/crossfade.

---

## Fremdrift

- [x] Krav og visuell retning samlet i v2.0.1-spesifikasjonen.
- [x] Nåværende katalog-, fokus-, spiller-, innstillings- og serverflyt kartlagt.
- [x] Task 1 – Redaksjonelle datamodeller og tester.
- [x] Task 2 – Felles stabil hero og hyllekomponenter.
- [x] Task 3 – Populært og nytt uten filterknapper.
- [x] Task 4 – Film- og TV-sider med kuraterte hyller.
- [x] Task 5 – Medieserverhylle og betinget serverikon.
- [x] Task 6 – Home-hero og 16:9 AuraSports-widget.
- [x] Task 7 – Modulbrytere og dynamisk navigasjon.
- [x] Task 8 – Stabil TV-redigering av alle inputfelt.
- [x] Task 9 – Menyfokus husker aktiv side.
- [x] Task 10 – Felles Amp-/videokontroller med 10 dp radius.
- [x] Task 11 – Full regresjonstest, lint og APK-bygg.
- [x] Task 12 – Overleveringsnotater oppdatert med kjente begrensninger.

### Task 1: Redaksjonelle datamodeller

**Files:**
- Create: `app/src/main/java/no/aura/launcher/EditorialVideo.kt`
- Modify: `app/src/main/java/no/aura/launcher/Catalog.kt`
- Test: `app/src/test/java/no/aura/launcher/EditorialVideoTest.kt`

**Interfaces:**
- Produces: `EditorialShelf`, `EditorialPage`, `popularEditorialPage()`, `mediaEditorialPage(type, continueItems, serverItems)`.

- [x] Skriv tester for maksimal radlengde, riktig medietype, deduplisering og tomme valgfrie hyller.
- [x] Kjør `./gradlew :app:testDebugUnitTest --tests no.aura.launcher.EditorialVideoTest` og bekreft rød test.
- [x] Implementer modellene og parallelle TMDB-kall i `Catalog`.
- [x] Kjør testen grønn.

### Task 2: Stabil hero og felles hyller

**Files:**
- Create: `app/src/main/java/no/aura/launcher/EditorialComponents.kt`
- Modify: `app/src/main/java/no/aura/launcher/MainActivity.kt`
- Test: `app/src/test/java/no/aura/launcher/EditorialFocusTest.kt`

**Interfaces:**
- Consumes: `EditorialPage` fra Task 1.
- Produces: `EditorialHero`, `EditorialPosterShelf`, `EditorialLandscapeShelf`, `GenreEntryShelf`, `heroAfterFocusDelay`.

- [x] Test at raskt fokusbytte velger siste tittel og at kortmål er konstante i/uten fokus.
- [x] Implementer fullbredde hero med crossfade og mørke gradienter.
- [x] Implementer 2:3 og 16:9 hyller med felles opp/ned/venstre-menyfokus.
- [x] Verifiser komponenttestene.

### Task 3: Populært og nytt

**Files:**
- Create: `app/src/main/java/no/aura/launcher/PopularPage.kt`
- Modify: `app/src/main/java/no/aura/launcher/MainActivity.kt`
- Modify: `app/src/main/java/no/aura/launcher/VideoLibrary.kt`
- Test: `app/src/test/java/no/aura/launcher/PopularPageModelTest.kt`

**Interfaces:**
- Consumes: `popularEditorialPage()` og komponentene fra Task 2.

- [x] Test nøyaktig fire hyller: populære filmer, populære serier, nye filmer og nye serier.
- [x] Fjern medietype-, populært/nytt- og sjangerfiltre fra flamme-siden.
- [x] La hero vise nummer én fra siste fokuserte strøm uten å flytte layouten.
- [x] Verifiser modell- og fokusflyt.

### Task 4: Film- og TV-sider

**Files:**
- Replace implementation in: `app/src/main/java/no/aura/launcher/VideoLibrary.kt`
- Modify: `app/src/main/java/no/aura/launcher/Viewing.kt`
- Test: `app/src/test/java/no/aura/launcher/VideoLibraryModelTest.kt`

**Interfaces:**
- Consumes: `mediaEditorialPage`, `EditorialHero` og hyllekomponentene.

- [x] Test at Filmsiden aldri inneholder TV og TV-siden aldri inneholder film.
- [x] Test rekkefølgen Aura Recommended, For deg, Fortsett å se, Dagens utvalg, server og sjangerhyller.
- [x] Filtrer de 15 nyeste uferdige elementene per medietype.
- [x] Bytt sjangerpiller til 16:9 sjangerinnganger og redaksjonelle sjangerhyller.
- [x] Verifiser tomme hyller og tastaturfri D-pad-navigasjon.

### Task 5: Medieserverinnhold og serverikon

**Files:**
- Modify: `app/src/main/java/no/aura/launcher/MediaServers.kt`
- Modify: `app/src/main/java/no/aura/launcher/MainActivity.kt`
- Modify: `app/src/main/java/no/aura/launcher/VideoLibrary.kt`
- Test: `app/src/test/java/no/aura/launcher/MediaServerVisibilityTest.kt`

**Interfaces:**
- Produces: `videoServerState`, `recentServerVideos(limit = 15)` og `hasConnectedVideoServer`.

- [x] Test ingen konto, musikk-only, utilgjengelig server og tilkoblet videoserver.
- [x] Hent de 15 nyeste videoelementene fra Plex/Emby/Jellyfin med eksisterende klientlag.
- [x] Vis «Nylig fra …»-hyllen bare ved reelt videoinnhold.
- [x] Skjul Medieserver-destinasjonen når ingen videoserver er tilkoblet.

### Task 6: Home-hero og AuraSports

**Files:**
- Modify: `app/src/main/java/no/aura/launcher/MainActivity.kt`
- Modify: `app/src/main/java/no/aura/launcher/EntertainmentPages.kt`
- Modify: `app/src/main/java/no/aura/launcher/Football.kt`
- Test: `app/src/test/java/no/aura/launcher/HomeContentTest.kt`

**Interfaces:**
- Produces: fast bakgrunnshero og `SportsHomeCard` i 16:9.

- [x] Test sportsdata for klokkeslett, live-status og installerte tilbyderapper.
- [x] Gjenopprett bakgrunnsheroen uten den ekspanderende hero-raden.
- [x] Gjør sportskortet 16:9 til høyre for Fortsett å se.
- [x] Vis tilbyderikoner uten bakgrunn og bare som snarvei når appen er installert.

### Task 7: Valgfrie moduler

**Files:**
- Create: `app/src/main/java/no/aura/launcher/ModuleSettings.kt`
- Modify: `app/src/main/java/no/aura/launcher/MainActivity.kt`
- Modify: `app/src/main/java/no/aura/launcher/SettingsPage.kt`
- Test: `app/src/test/java/no/aura/launcher/ModuleSettingsTest.kt`

**Interfaces:**
- Produces: `ModuleFlags(amp, sports, live)`, `visibleDestinations(flags, hasVideoServer)`.

- [x] Test alle kombinasjoner av modulflagg og serversynlighet.
- [x] Legg til Moduler-seksjon med brytere for AuraAmp, AuraSports og AuraLive.
- [x] Filtrer navigasjon og Home-innhold gjennom `visibleDestinations`.
- [x] Send aktiv, deaktivert side tilbake til Home før destinasjonen fjernes.

### Task 8: Stabile inputfelt i Innstillinger

**Files:**
- Modify: `app/src/main/java/no/aura/launcher/SettingsPage.kt`
- Modify: `app/src/main/java/no/aura/launcher/AmcSettings.kt`
- Modify: `app/src/main/java/no/aura/launcher/AmpConnectionSettings.kt`
- Modify: `app/src/main/java/no/aura/launcher/Football.kt`
- Test: `app/src/test/java/no/aura/launcher/SettingsInputModelTest.kt`

**Interfaces:**
- Produces: `TvSettingsField` og `SettingsEditDialog`.

- [x] Test klikk-for-redigering, avbryt, lagre, hemmelig tekst og fokusretur.
- [x] Erstatt direkte `OutlinedTextField`-bruk med stabile rader som åpner full dialog.
- [x] Behold Settings-panelets mål mens tastatur/dialog er åpen.
- [x] Verifiser at Back returnerer fokus til feltet som åpnet dialogen.

### Task 9: Menyfokus på aktiv side

**Files:**
- Modify: `app/src/main/java/no/aura/launcher/MainActivity.kt`
- Test: `app/src/test/java/no/aura/launcher/NavigationFocusTest.kt`

**Interfaces:**
- Produces: `menuEntryFor(page, visibleDestinations)`.

- [x] Test at venstre fra hver side lander på tilsvarende menyelement.
- [x] Koble `NavigationRail` sin første fokusforespørsel til aktiv destinasjon.
- [x] Behold eksisterende vertikal menybevegelse etter at menyen er åpnet.

### Task 10: Samlet spillerdesign

**Files:**
- Modify: `app/src/main/java/no/aura/launcher/AmpPlayerUi.kt`
- Modify: `app/src/main/java/no/aura/launcher/VideoControls.kt`
- Test: `app/src/test/java/no/aura/launcher/VideoControlsTest.kt`

**Interfaces:**
- Produces: felles transportrekkefølge og 10 dp kontrollflate.

- [x] Test videoens kontrollrekkefølge med/uten alternative kilder.
- [x] Gjenbruk Amp-transportens visuelle mål og progresjonsring i video.
- [x] Koble høyttaler til Lyd og språk, CC til undertekst og innstillinger til kilde/avspiller.
- [x] Endre kontroll- og dialogradius til 10 dp uten å endre Media3-sporvalg.

### Task 11: Full verifisering og bygg

**Files:**
- Update: `update-v2.0.1.md`

- [x] Kjør fokuserte tester etter hver task.
- [x] Kjør `./gradlew clean :app:testDebugUnitTest :app:lintDebug :app:assembleDebug`.
- [x] Bekreft at APK finnes i `app/build/outputs/apk/debug/app-debug.apk`.
- [x] Ikke installer APK uten en ny, eksplisitt beskjed.

### Task 12: Overlevering

**Files:**
- Update: `update-v2.0.1.md`

- [x] Kryss av alle faktisk fullførte punkter; la uferdige stå åpne.
- [x] Legg inn berørte filer og eventuelle kjente avvik under «Resultat».
- [x] Legg inn testkommando, byggresultat og APK-sjekksum.

## Resultat

Oppdateres fortløpende. En oppgave krysses ikke av før kode og tilhørende test er verifisert.

### Status 2026-11-20 23:49

Task 1–9 og det meste av Task 10 ble gjort av GPT/Codex, som stoppet på bruksgrensen kl. 23:30. Claude fullførte Task 10–12.

**Task 10, siste del:**
- videospilleren bruker nå den felles `AmpTransport` (`large = true`); den separate kopien `VideoTransport` er fjernet;
- spolelinjens fokusramme bruker `playerControlRadiusDp()` (10 dp) i stedet for 6 dp.

**Bygg og test:**

```bash
ANDROID_HOME=$HOME/Library/Android/sdk JAVA_HOME='/Applications/Android Studio.app/Contents/jbr/Contents/Home' \
  ./gradlew clean :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

- `BUILD SUCCESSFUL`, 48 enhetstester, 0 feil.
- 0 kompilatoradvarsler. GPT-koden ga 5 advarsler, som er rettet: unødvendig `?.` i `AmpPage.kt`, betingelse som alltid er sann i `EntertainmentPages.kt`, og AutoMirrored-ikoner i `AmpPlayerUi.kt` og `VideoControls.kt`.
- Lint: 54 advarsler, 0 feil. Alle er fra før og gjelder kodestil og avhengighetsversjoner (`UseKtx`, `UnusedResources` og lignende).
- APK: `app/build/outputs/apk/debug/app-debug.apk`, 28 044 213 byte.
- SHA-256: `3c2c207eb399708ff5fa243a2dea3b4b787e563f63675cd33017f9ecf715dffe`
- APK-en er ikke installert.

**Berørte filer:**
- Main (`app/src/main/java/no/aura/launcher/`): `AmcSettings.kt`, `AmpConnectionSettings.kt`, `AmpPage.kt`, `AmpPlayerUi.kt`, `Catalog.kt`, `EditorialComponents.kt` (ny), `EditorialVideo.kt` (ny), `EntertainmentPages.kt`, `Football.kt`, `MainActivity.kt`, `MediaServers.kt`, `ModuleSettings.kt` (ny), `PopularPage.kt` (ny), `SettingsPage.kt`, `VideoControls.kt`, `VideoLibrary.kt`, `Viewing.kt`.
- Test (`app/src/test/java/no/aura/launcher/`): `EditorialFocusTest`, `EditorialVideoTest`, `HomeContentTest`, `MediaServerVisibilityTest`, `ModuleSettingsTest`, `NavigationFocusTest`, `PlayerControlsModelTest`, `PopularPageModelTest`, `SettingsInputModelTest`, `VideoControlsTest`, `VideoLibraryModelTest`.

**Kjente begrensninger:**
- **Ikke sett på TV.** Fokusflyt, crossfade i hero, tastaturdialoger og D-pad er bare dekket av enhetstester på modellnivå, så punktene under «Review Focus» bør sjekkes på en ekte TV.
- **Endret fokusfarge.** Videoknappene har nå samme fokusutseende som Amp: hvit ring og hvitt ikon. Før var ikonet oransje ved fokus.
- **To tekstfelt utenfor Innstillinger** bruker fortsatt `OutlinedTextField` direkte, med vilje: søkefeltet på Home og AuraAmp-søket. Profilnavnet redigeres allerede i en egen dialog.

