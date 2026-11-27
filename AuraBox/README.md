# AuraBox – AuraOS for PC, Mac, nettbrett og iPad

AuraBox er en kopi av AuraOS (Android TV-launcheren) med versjoner for flere enheter. Originalen i `../AuraOS` er ikke endret.

| Mappe | Enhet | Teknologi |
|---|---|---|
| `tv/` | Android TV (originalen, bare flyttet fra `app/`) | Kotlin, Jetpack Compose, Media3 |
| `shared/` | Felles kode for de tre under | Kotlin Multiplatform og Compose Multiplatform 1.12 |
| `desktop/` | Mac, Windows og Linux | Compose for Desktop (JVM) |
| `android-tablet/` | Android-nettbrett og -telefoner | Android-app (AGP 9) med `shared` |
| `ipad/` | iPad | Kotlin/Native-rammeverk og Xcode-prosjekt i `ipad/iosApp` |

## Hvorfor Compose Multiplatform

TV-appen er skrevet i Jetpack Compose. Compose Multiplatform bruker de samme API-ene (`Box`, `LazyRow`, `material3` …) på Android, JVM-desktop og iOS. Derfor kan brukergrensesnittet og TMDB-laget deles nesten uendret. Andre valg ville betydd å skrive alt på nytt: Flutter eller React Native for alle plattformene, eller SwiftUI for iPad og Electron for desktop.

De Android-spesifikke delene er byttet ut slik:

| TV-appen | AuraBox |
|---|---|
| `HttpURLConnection` | Ktor-klient: OkHttp (Android), Java HttpClient (desktop), NSURLSession (iOS) |
| Coil 2.7 | Coil 3 (multiplattform) |
| `org.json` / `java.time` | TV-appens egen JSON-leser (allerede ren Kotlin) og `kotlinx-datetime` |
| `BuildConfig`-nøkler | `AuraKeys.kt`, generert i `shared/build/` fra `local.properties`. Nøklene kommer aldri inn i kildekoden. |
| SharedPreferences og Keystore | Nettbrett: samme Keystore-kryptering. Desktop: `java.util.prefs`. iPad: `NSUserDefaults`. |
| LocationManager | Bare nettbrett. Desktop og iPad bruker by fra Innstillinger, ellers byen i tidssonen. |
| PackageManager («Alle apper») | Bare nettbrett, som et rutenett for touch |
| Android-systemfonter på sjangerkortene | Nettbrett bruker de samme fontene. Mac/iPad/Windows/Linux bruker lignende fonter (Didot, Marker Felt, Snell Roundhand …). |
| D-pad og fokus | Touch (trykk, sveip på hero), mus (hover, ‹ ›-piler på radene) og tastatur (Tab, Esc = tilbake) |

Layouten tilpasses bredden. Under 600 dp er det bunnmeny (Hjem, Filmer, Serier, Sport, Mer). Bredere skjermer får sidemeny med etiketter, og høyden på heroen og størrelsen på kortene skaleres.

## Bygging

```bash
export ANDROID_HOME=$HOME/Library/Android/sdk
export JAVA_HOME='/Applications/Android Studio.app/Contents/jbr/Contents/Home'
./gradlew :desktop:run                       # kjør på Mac
./gradlew :desktop:packageDmg                # desktop/build/compose/binaries/main/dmg/AuraBox-<versjon>.dmg
desktop/packaging/build-installers.sh        # dist/: AuraBox-Setup-<versjon>.exe, aurabox_<versjon>_amd64.deb, zip og tar.gz
./gradlew :android-tablet:assembleDebug      # android-tablet/build/outputs/apk/debug/
./gradlew :android-tablet:assembleRelease    # R8-krympet, signert med debug-nøkkelen
./gradlew :desktop:snapshot                  # skjermbilder uten skjerm: desktop/build/snapshots/*.png
```

Pakkingen bruker en JDK 21 med `jpackage`. Android Studios JBR mangler `jpackage`. Gradle finner JDK-en selv, eller du kan sette `-Paura.packagingJdk=/sti/til/jdk`.

Versjonsnummeret står ett sted: `appVersion` i `desktop/build.gradle.kts`.

iPad (krever Xcode):

```bash
ipad/build-ipa.sh                            # dist/AuraBox-ipad-unsigned.ipa (krever MobileVLCKit i ipad/iosApp/Vendor)
```

Xcode-prosjektet kaller `./gradlew :ipad:embedAndSignAppleFrameworkForXcode` selv. Uten Xcode kan iOS-modulen slås av med `-Paura.ios=false`.

## Design (desktop og nettbrett)

Designet gjelder hele appen, også AuraAmp, som skal ligne mest mulig på den frittstående AuraAmp-appen:
- Ny hvit AuraBox-logo (`ui/Logos.kt`): en ring rundt fem lydstolper som danner en avspillingstrekant. Den viser at appen samler film og musikk.
- Menyen er en smal pille med utfylte ikoner. Aktivt ikon er oransje uten bakgrunn, og AuraAmp har sitt eget lydbølgeikon.
- Søkefeltet øverst skriver man rett i. I AuraAmp søker det i musikk (Deezer og AMC), ellers i filmer og serier (TMDB).
- Store avrundede paneler og en mørk bakgrunn med grønt skjær. «Spill nå» er en hvit pille med en sort spillesirkel og oransje ring, valgte chips er mintgrønne og hjertet er rødt.
- **AuraAmp:**
  - Navigasjon med tekstfaner og en glidende linje (ingen piller): Home, Discover, Radio, AMC library, Media servers og Downloads.
  - Home har «Trending», «Playlists for you» og «New charts» med hjerte, spill og flere valg.
  - Artistsiden har fanene Overview, Releases, Similar artists og About, med siste utgivelser, offisielle lenker og populære spor.
  - Spilleliste- og albumsider har en sportabell (#, tittel, album, varighet).
  - Høyre kolonne har «Now playing» med lydbølge og «My Library» (likte sanger og spillelister).
  - Spillerlinjen nederst, med lydbølge, gjelder bare AuraAmp-området.
- **Bla gjennom musikk:**
  - AuraMusic Companion (AMC): artister → album → spor, «nylig lagt til» og søk i biblioteket (`/api/library/*`).
  - Plex, Jellyfin og Emby: musikkbibliotek → artister → album → spor, med omslag via en lokal relé der tokenet blir i headerne.

## Språk

- Engelsk er standard, og norsk er andrespråk.
- I tillegg: tysk, fransk, spansk, portugisisk, nederlandsk, dansk, svensk, polsk, russisk, ukrainsk, japansk, koreansk og kinesisk (forenklet).
- Språket følger enheten første gang og kan byttes under Settings → Language. TMDB-titler og -beskrivelser hentes på samme språk.
- All tekst skrives på engelsk med `t("…")`. Oversettelsene ligger i `shared/.../I18nPart1-4.kt`, én rad per tekst med alle språkene.
- Det er rundt 390 tekster. Mangler en oversettelse, vises engelsk.
- Oversettelsene er laget av meg og bør leses gjennom av noen som har språket som morsmål før lansering.

## Video («Watch»)

- Tittelsider har én «Watch»-knapp:
  - Tittelen på en tilkoblet Plex-, Jellyfin- eller Emby-server kommer først, som på TV.
  - Deretter kommer UltraMax-kildene, sortert etter kvalitetsinnstillingen fra AuraOS v2. Den beste kilden innenfor taket velges automatisk.
- Kvaliteten velges under Settings → Playback: Highest available, Up to 1080p, 720p eller 480p.
- Spilleren har menyer for lyd og språk, undertekster og kilde, og går automatisk videre til neste kilde (fra samme posisjon) hvis en kilde feiler.
- **Desktop:** libVLC tegnes inne i hovedvinduet. Fullskjerm dekker også menyen.
- **Android:** Media3 med FFmpeg for lyd. Lydspor og undertekster velges i Media3 sine egne menyer, og kilden i menyen øverst.

## Integrasjoner fra AuraOS (beholdt)

Integrasjonene fra TV-appen ligger i `shared/src/jvmMain`, et felles kildesett for Android og desktop. Koden er hentet uendret fra `tv/`, eller med minst mulig tilpasning:

| Integrasjon | Kilde i AuraBox | Endring fra TV-appen |
|---|---|---|
| AuraConnect / AuraCortex | `cortex/Coretex.kt` | Ingen (identisk fil) |
| UltraMax | `os/v2/ultramax/UltraMax.kt` og `UltraCodeStore.kt` | Ingen. Keystore-lagringen ligger i `androidMain`, og desktop bruker en fil-vault. |
| SIMKL (AUTH V2) | `os/v2/simkl/SimklV2Client.kt` og `jvm/Simkl.kt` | Android sin `Base64` er byttet til `java.util.Base64` med samme API. |
| AMC (AuraMusic Companion) | `jvm/Amc.kt` | Enhetsnavn og -type kommer fra plattformen (TABLET/PHONE/DESKTOP). |
| AuraAmp (Deezer, Eclipse-ARL, spillelister, kø) | `jvm/AmpMusic.kt` og `jvm/AmpConnections.kt` | Spilleren går gjennom `AudioBackend` (Media3 på Android). |
| Spotify-import (PKCE) | `jvm/Spotify.kt` | Portert fra AuraMusicEngine sin `SpotifyImport.java`. Bruker de registrerte redirectene: `auraamp://spotify/callback` (Android) og `http://127.0.0.1:8765/callback` (desktop). |
| Sportmonks | `commonMain/.../Sports.kt` | Felles kode (også for iPad): favorittlag og -ligaer, TV-region, internasjonale tilbydere, TV-kanaler og «Din kamp». |
| TMDB | `commonMain/.../tmdb` | Felles kode med samme repository, buffere og regler |

Nøklene `TMDB_READ_TOKEN`, `SIMKL_CLIENT_ID`, `SPORTMONKS_API_KEY`, `OMDB_API_KEY` og `SPOTIFY_CLIENT_ID` leses fra `local.properties`. De genereres inn i `shared/build/` og kommer aldri inn i kildekoden.

## Status per plattform (21.11.2026)

### Android-nettbrett og -mobil (`android-tablet/`)
- Bygget: én APK for alle enheter.
  - Release: 9,7 MB (R8, signert med debug-nøkkelen). Debug: 32 MB.
  - Ligger i `android-tablet/build/outputs/apk/`.
- Ikke installert eller testet på en enhet.
- Med:
  - TMDB, SIMKL og Sportmonks.
  - UltraMax «Se nå».
  - Plex, Jellyfin og Emby: egen side og «Spill fra …» på tittelsider.
  - AuraAmp (nytt design) med AMC, Deezer, radio, favoritter, nylig spilt, servermusikk og nedlastinger.
  - AuraConnect-mottak og Spotify-import.
  - «Alle apper».
- Avspilling skjer i appen med Media3 1.9.0 og Jellyfins FFmpeg-dekoder (`org.jellyfin.media3:media3-ffmpeg-decoder:1.9.0+1`):
  - Video bruker enhetens maskinvaredekoding, som er best for batteri og HDR.
  - Lyd bruker enhetens dekodere når de finnes. Ellers tar FFmpeg over (DTS, TrueHD/MLP, AC3, E-AC3, AAC, MP3, FLAC, ALAC).
  - Spilleren har Media3 sine egne kontroller med valg av lydspor og undertekster.
  - Media3 er låst til 1.9.0, versjonen FFmpeg-dekoderen er bygget mot. TV-appen bruker fortsatt 1.11.1.
  - R8 beholder FFmpeg-rendereren med en egen keep-regel (`android-tablet/proguard-rules.pro`), sjekket i release-APK-en.
- Valgt i stedet for libVLC, som ga en APK på 59 MB per arkitektur.
- Spotify bruker `auraamp://spotify/callback`. Er både AuraAmp og AuraBox installert, spør Android hvilken app som skal åpne lenken.

### Mac, Windows og Linux (`desktop/`)
- Versjon 1.1.0 for alle tre. Bygget på Mac med `desktop/packaging/build-installers.sh` og `:desktop:packageDmg`:
  - **Windows:** `AuraBox-Setup-1.1.0.exe` (NSIS). Vanlig installasjonsveiviser som ikke trenger administrator: installerer for brukeren i `%LOCALAPPDATA%\Programs\AuraBox`, med snarvei i Start-menyen og på skrivebordet, og «Avinstaller» under Innstillinger → Apper. Kjøres den igjen, oppdateres AuraBox. Den lukker en åpen AuraBox og beholder innstillinger og innlogginger. Java og libVLC følger med. Veiviseren er på engelsk, norsk og de andre appspråkene.
  - **Linux:** `aurabox_1.1.0_amd64.deb` for Ubuntu, Mint og Debian. Dobbeltklikk åpner App Center, som installerer appen og VLC-bibliotekene den trenger. Appen havner i menyen («AuraBox») og som kommandoen `aurabox`. Java følger med. Andre distribusjoner bruker `AuraBox-linux-x64.tar.gz`.
  - **Mac:** `AuraBox-1.1.0.dmg` med ikon. Appen er startet her uten feil.
  - Windows-installasjonen er ikke signert, så SmartScreen viser «Windows beskyttet PC-en». Velg «Mer info» → «Kjør likevel». Et kodesigneringssertifikat (fra ca. 1 500 kr i året) fjerner varselet.
  - NSIS (`makensis`) hentes som Homebrew-flaske og pakkes ut i `tools/nsis` (git-ignorert), uten å installeres: `brew fetch makensis`, og pakk ut fila fra `brew --cache makensis`.
- Med: samme integrasjoner som nettbrettet, unntatt «Alle apper».
- Avspilling skjer i appen med innebygd libVLC 3.0.24 fra videolan.org (SHA-256 kontrollert):
  - Musikk spilles i AuraAmp.
  - Video vises inne i hovedvinduet over innholdet, med menyen synlig. libVLC-bildene tegnes av Compose.
  - Videokontroller: fullskjerm (F eller knapp) som dekker menyen og setter vinduet i fullskjerm, Esc for å gå ut, hopp med ←/→, mellomrom for pause, og volum.
  - Kontrollene skjules etter 3 sekunder uten musebevegelse. Sjekket med `./gradlew :desktop:videoSnapshot`.
  - Mac-appen (DMG ≈159 MB) laster libVLC fra `Contents/app/resources/libvlc`, sjekket ved oppstart.
  - Windows-zip (≈149 MB) har libVLC ved siden av jar-filen.
  - Linux bruker systemets libvlc (`apt install vlc`).
- Testet på Mac med innebygd libVLC (`./gradlew :desktop:vlcSmoke`):
  - Lyd fra Deezer spilte (posisjon 3,6 av 30 s).
  - Video ble dekodet til 1280×720 (209 bilder på 8 s).
- Strømmer fra medieservere går gjennom en lokal relé (`127.0.0.1`), så servertokenet aldri når spilleren.
- Hemmeligheter lagres i `~/Library/Application Support/AuraBox/vault` som filer bare brukeren kan lese. Forslag: Keychain.
- Ikke kjørt på Windows eller Linux. Pakkene er bare kontrollert her: installasjonsfila kjører uten administrator («asInvoker»), og .deb-fila har riktige filrettigheter, eier, menyoppføring og avhengigheter.

### iPad (`ipad/`): fullversjon
- Samme funksjoner som Android og desktop: AuraAmp (Deezer, AMC, Plex/Jellyfin/Emby, Spotify-import), AuraConnect (mottaker for AuraAmp på mobil), AMC, SIMKL, UltraMax og «Watch» med automatisk beste kilde og bytte av lyd, undertekst og kilde.
- Integrasjonene er flyttet fra `jvmMain` til felles kode (`commonMain`). `no.aura.compat` har felles utgaver av Java-kallene koden brukte (org.json, URLEncoder, Base64, SHA-256, URI, låser). HTTP går gjennom Ktor: OkHttp på Android, Java HttpClient på desktop og NSURLSession på iPad.
- Plattformdeler på iPad (`shared/src/iosMain`, `ipad/`):
  - AuraConnect: ktor-network for TCP og UDP. Kryptoen er P-256 ECDH og AES-256-GCM på OpenSSL (cryptography-kotlin), med samme nøkkelformat som JCA. Test på simulatoren viser at resultatet er byte for byte likt JVM-en.
  - Hemmeligheter lagres i Keychain (kun denne enheten). Innstillinger lagres i NSUserDefaults.
  - Musikk og video spilles med MobileVLCKit 3.7.5 fra videolan.org, sjekket med SHA-256. Musikken fortsetter i bakgrunnen.
  - Spotify-innlogging går gjennom ASWebAuthenticationSession med `auraamp://spotify/callback`.
  - Swift-siden ligger i `ipad/iosApp/iosApp/NativeBridge.swift`.
- MobileVLCKit (git-ignorert) må ligge i `ipad/iosApp/Vendor/MobileVLCKit.xcframework`. Den hentes fra CocoaPods-specen (`MobileVLCKit-3.7.5-a213fd11-6de05adc.tar.xz`, sha256 `a76f7a6c…e6be`).
- Bygg: `ipad/build-ipa.sh` → `dist/AuraBox-ipad-unsigned.ipa` (arm64, iPadOS 16+). AltStore/SideStore med AltServer på Windows-serveren signerer appen og fornyer signaturen hver 7. dag.
- Testet: krypto-interop, TCP-transport, strømrelé, JSON/URL/SHA og oppstart av alle integrasjoner (`:shared:iosSimulatorArm64Test`, `:ipad:iosSimulatorArm64Test`).
- Ikke testet: appen på en ekte iPad og i simulatorvinduet.
- Begrenset av iPadOS:
  - Automatisk oppdaging av enheter (UDP-kringkasting) krever Apples multicast-tillatelse, som en sideinstallert app ikke får. AMC-adressen må skrives inn. AuraAmp på mobil kobler til via QR-koden eller adressen.
  - «Alle apper» og direkte-TV finnes ikke på iPad.
  - Plassering til været hentes ikke. Sett by i Innstillinger.

### Felles, ikke med ennå
- Profiler. AuraBox har én profil, «main», og samme eierprofil som TV-en for SIMKL.
- AuraAmp-skjermsparer og Live/TV-kanaler. Live/TV-kanaler finnes bare på Android TV.
