# Home, AuraSports og AuraAmp Consistency Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Bygg et mer innholdsrikt Home, søkbare fotballfavoritter og ett felles filter-/handlingsspråk for AuraSports, AuraAmp og Min liste.

**Architecture:** Behold dagens Compose-sider og lokale lagringsmodeller, men trekk beslutningslogikk ut i testbare Kotlin-funksjoner. `FootballSettings` eier Sportmonks-søk, terminliste, favoritter og tilbydercache; Home og AuraSports konsumerer samme tilstand. Eksisterende `Pill` beholdes for vanlige handlinger, mens en ny felles filterkomponent brukes for valgte/ikke-valgte visninger.

**Tech Stack:** Kotlin, Jetpack Compose for TV, Android SharedPreferences/Keystore, Sportmonks Football API v3, JUnit 4/kotlin-test.

**Spec:** `docs/superpowers/specs/2026-11-20-home-sports-amp-consistency-design.md`

## Global Constraints

- Sluttbygget installeres kun på `emulator-5554`, aldri på en fysisk TV i denne oppgaven.
- Sportmonks-token skal forbli i Android Keystore/ignorert lokal konfigurasjon og aldri logges eller vises.
- Home-katalogen skal ikke utløse nye AuraStreams-/TorBox-oppslag.
- Alle nye former bruker 10 dp radius; tilbyderlogoer har ingen bakgrunnsflate.
- Fokus bruker oransje markør/ikon og må fungere med kun D-pad.
- Eksisterende brukerendringer i parent-repoet skal ikke committes eller endres. AuraOS-mappen er untracked i parent-repoet, så planen bruker verifiserte arbeidscheckpoint i stedet for git-commits.

## Review Focus

- Sportmonks-søk med tom streng, 1 tegn eller nettverksfeil skal ikke overskrive lagrede favoritter; dekkes i Task 2.
- Flere favorittkamper samtidig skal velges deterministisk: direkte, nærmeste kommende, nyeste ferdige; dekkes i Task 2.
- En kanal uten installert app skal fortsatt vises, men ikke kunne åpnes; dekkes i Task 2.
- Mer enn 10 fortsett-poster med duplikater skal gi nøyaktig de 10 nyeste unike; dekkes i Task 1.
- Film/TV-filter skal bruke alle lagrede nøkler, ikke bare allerede lastede TMDB-sider; dekkes i Task 3.

---

### Task 1: Home-rader for fortsett og AuraAmp-spillelister

**Files:**
- Modify: `app/src/main/java/no/aura/launcher/Viewing.kt`
- Modify: `app/src/main/java/no/aura/launcher/EntertainmentPages.kt`
- Modify: `app/src/main/java/no/aura/launcher/MainActivity.kt`
- Create: `app/src/test/java/no/aura/launcher/HomeContentTest.kt`

**Interfaces:**
- Produces: `internal fun selectHomeContinue(items: List<ResumeItem>, watched: Set<String>, limit: Int = 10): List<ResumeItem>`
- Produces: `@Composable internal fun HomeAmpPlaylists(playlists: List<AuraPlaylistReference>, menu: FocusRequester, onFocused: (FocusRequester) -> Unit, open: (AuraPlaylistReference) -> Unit)`
- Consumes: `AmpConnections.playlists`, `ContinueShelf`, eksisterende `ResumeItem` og AuraAmp-coverressurser.

- [ ] **Step 1: Skriv `HomeContentTest` som forventer nyeste unike 10 elementer, filtrerer sett episode og returnerer færre enn 10 når kilden er kort.**

- [ ] **Step 2: Kjør `./gradlew :app:testDebugUnitTest --tests no.aura.launcher.HomeContentTest` og bekreft forventet feil fordi `selectHomeContinue` mangler.**

- [ ] **Step 3: Implementer `selectHomeContinue(...)` i `Viewing.kt` og bruk den i `MainActivity.kt` i stedet for lokal `.take(20)`-logikk.**

- [ ] **Step 4: Implementer `HomeAmpPlaylists(...)` i `EntertainmentPages.kt` som fullbredde 16:9-rad, skjult ved tom liste, og koble raden under `ContinueShelf` på Home for hovedprofilen. Fjern sportswidgetens breddebegrensning fra fortsett-raden.**

- [ ] **Step 5: Kjør `HomeContentTest` og `:app:assembleDebug`; forvent grønt resultat. Registrer et arbeidscheckpoint i planen.**

### Task 2: Sportmonks-søk, favoritter, terminvindu og tilbydersnarveier

**Files:**
- Modify: `app/src/main/java/no/aura/launcher/Football.kt`
- Modify: `app/src/main/java/no/aura/launcher/EntertainmentPages.kt`
- Modify: `app/src/main/java/no/aura/launcher/SettingsPage.kt`
- Extend: `app/src/test/java/no/aura/launcher/FootballParsingTest.kt`
- Create: `app/src/test/java/no/aura/launcher/FootballFavoritesTest.kt`

**Interfaces:**
- Produces: `internal data class FootballFavourite(val id: Long, val name: String, val logo: String?)`
- Produces: `FootballSettings.favoriteTeams`, `FootballSettings.favoriteLeagues`, `searchTeams(query: String)`, `searchLeagues(query: String)`, `toggleTeam(...)`, `toggleLeague(...)`, `stations(matchId: Long)`.
- Produces: `internal fun selectFavouriteMatch(matches: List<FootballMatch>, teamIds: Set<Long>, leagueIds: Set<Long>): FootballMatch?`
- Extends: `FootballMatch` with `leagueId`, `homeId`, `awayId` and `startsAtEpochSeconds`.
- Consumes: Sportmonks `/teams/search/{query}`, `/leagues/search/{query}`, fixture range/livescore and TV-station endpoints.

- [ ] **Step 1: Utvid parsertesten med ID-er og starttid, og skriv `FootballFavoritesTest` for direktekamp-prioritet, favorittlag foran liga, kommende før ferdig og ingen treff gir `null`.**

- [ ] **Step 2: Kjør de to testklassene og bekreft forventede feil på manglende felt/funksjoner.**

- [ ] **Step 3: Utvid `FootballMatch`, parsing og `selectFavouriteMatch(...)` minimalt til testene blir grønne.**

- [ ] **Step 4: Skriv parsertester for Sportmonks liga-/lagsøk, inkludert manglende logo og ugyldig ID; kjør og bekreft rød test.**

- [ ] **Step 5: Implementer søkemetoder og JSON-lagring av favoritter i `FootballSettings`. Strenger kortere enn 2 tegn skal returnere tomt uten nettverkskall; nettverksfeil skal ikke endre favorittene.**

- [ ] **Step 6: Bytt dagens datooppslag til tre dager bakover/sju dager fremover, behold livescore-oppdatering hvert minutt og fem minutters termin-cache. Dedupliser på kamp-ID.**

- [ ] **Step 7: Bygg søk, resultatrader og lagrede favoritter i `FootballPreferences`. Bruk eksisterende settings-layout og la hver favoritt kunne fjernes lokalt.**

- [ ] **Step 8: Fjern heroens store «Tilbydere»-knapp. Legg `FootballProviderRow` direkte i synlige kampkort, cache oppslag per kamp og vis rene logoer. Aktiver bare logoer som `broadcasterApp(...)` kan koble til en installert Leanback-app.**

- [ ] **Step 9: Endre `SportsWidget` til å bruke `selectFavouriteMatch`; skjul widgeten når ingen favorittkamp finnes. Koble den som egen Home-rad under Amp-spillelistene.**

- [ ] **Step 10: Kjør alle fotballtester og `:app:assembleDebug`; forvent grønt resultat. Registrer et arbeidscheckpoint.**

### Task 3: Felles filterstil og Film/TV-filter i Min liste

**Files:**
- Modify: `app/src/main/java/no/aura/launcher/MainActivity.kt`
- Modify: `app/src/main/java/no/aura/launcher/VideoLibrary.kt`
- Modify: `app/src/main/java/no/aura/launcher/Football.kt`
- Create: `app/src/test/java/no/aura/launcher/WatchlistFilterTest.kt`

**Interfaces:**
- Produces: `@Composable internal fun FilterButton(label: String, selected: Boolean, icon: ImageVector? = null, modifier: Modifier = Modifier, onClick: () -> Unit)`
- Produces: `internal enum class WatchlistFilter { ALL, MOVIES, TV }`
- Produces: `internal fun filterWatchlistKeys(keys: Set<String>, filter: WatchlistFilter): Set<String>`
- Consumes: `TitleRef.parse(key).type` og eksisterende `WatchlistPage`.

- [ ] **Step 1: Skriv `WatchlistFilterTest` for blandede film-/TV-nøkler, ugyldige nøkler og `ALL`; kjør og bekreft rød test.**

- [ ] **Step 2: Implementer `WatchlistFilter` og `filterWatchlistKeys(...)`, filtrer før TMDB-oppløsning og kjør testen grønn.**

- [ ] **Step 3: Implementer `FilterButton` med hvit valgt flate, transparent ikke-valgt flate, 10 dp radius, hvit kontur og oransje fokus.**

- [ ] **Step 4: Erstatt sorteringsknappene i `VideoLibrary`, `SportsPage` og `WatchlistPage` med `FilterButton`. Legg «Alle», «Film» og «TV» på både Min liste og Likte.**

- [ ] **Step 5: Kjør `WatchlistFilterTest`, hele enhetstestsuiten og `:app:assembleDebug`; forvent grønt resultat. Registrer et arbeidscheckpoint.**

### Task 4: AuraAmp-filtre og ikonbasert minispiller

**Files:**
- Modify: `app/src/main/java/no/aura/launcher/AmpPage.kt`
- Modify: `app/src/main/java/no/aura/launcher/AmpPlayerUi.kt` hvis eksisterende transportikon må gjenbrukes.
- Create: `app/src/test/java/no/aura/launcher/AmpNavigationModelTest.kt`

**Interfaces:**
- Produces: `internal enum class AmpAction { EXPAND, QUEUE, SCREENSAVER }`
- Produces: `internal fun availableMiniActions(hasTrack: Boolean): List<AmpAction>`
- Consumes: `FilterButton`, `AmpAmbientSettings`, `AmpFullPlayer`, eksisterende `miniPlayer: FocusRequester`.

- [ ] **Step 1: Skriv `AmpNavigationModelTest`: med spor returneres utvid/kø/skjermsparer i den rekkefølgen; uten spor returneres kø/skjermsparer. Kjør og bekreft rød test.**

- [ ] **Step 2: Implementer `AmpAction` og `availableMiniActions(...)`; kjør testen grønn.**

- [ ] **Step 3: Bytt Amp-topplinjen til `FilterButton`/runde ikonhandlinger for Oppdag, Spillelister, Bibliotek, Søk og AuraConnect. Fjern skjermsparer fra topplinjen.**

- [ ] **Step 4: Bytt «Åpne spiller» og «Kø · n» til bakgrunnsløse ikoner for utvid og kø, legg til skjermsparerikon, og behold transportkontrollene. Første tilgjengelige ikon mottar `miniPlayer`-fokus.**

- [ ] **Step 5: Kontroller fokusregler: ned fra alle musikkort går til første minispillerhandling; opp går tilbake til aktiv innholdsrad; høyre/venstre går mellom minispillerhandlingene uten å hoppe til sidemenyen.**

- [ ] **Step 6: Kjør Amp-testen, hele enhetstestsuiten og `:app:assembleDebug`; forvent grønt resultat. Registrer et arbeidscheckpoint.**

### Task 5: Integrasjon og 1080p-emulatorverifisering

**Files:**
- Modify only if verification reveals a regression in files from Tasks 1–4.
- Update: `docs/superpowers/plans/2026-11-20-home-sports-amp-consistency.md` checkboxes/checkpoints.

**Interfaces:**
- Consumes all prior task outputs.
- Produces a verified debug APK installed only on `emulator-5554`.

- [ ] **Step 1: Kjør `JAVA_HOME=/Users/awesomedad/Library/Java/JavaVirtualMachines/jdk-21.0.6+7/Contents/Home ./gradlew :app:testDebugUnitTest :app:assembleDebug`; forvent `BUILD SUCCESSFUL`.**

- [ ] **Step 2: Installer med eksplisitt emulator-target: `adb -s emulator-5554 install -r app/build/outputs/apk/debug/app-debug.apk`. Kontroller først at target-modellen er emulator og ikke Google TV Streamer.**

- [ ] **Step 3: Test Home med D-pad: 10 fortsett-kort, Amp-spillelister under, favorittkampwidget under der, og stabil retur til første kort.**

- [ ] **Step 4: Test AuraSports: søk etter liga/lag, legg til/fjern favoritt, filtrer kamper, se tilbyderlogoer uten bakgrunn og åpne en installert app.**

- [ ] **Step 5: Test AuraAmp: ikonfiltre, direkte ned-navigasjon til utvid/kø/skjermsparer, full spiller og retur.**

- [ ] **Step 6: Test Min liste og Likte med Alle/Film/TV og bekreft at alle lagrede elementer blir funnet uavhengig av innlastingsside.**

- [ ] **Step 7: Ta skjermbilder av Home, AuraSports, AuraAmp og Min liste for visuell kontroll. Rapporter eventuelle begrensninger i Sportmonks-dekningen uten å vise API-token.**
