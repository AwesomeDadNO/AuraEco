# AuraStore – API og pluginformat

**Status:** Utkast til intern wiki, 29. november 2026. AuraStore har innebygd katalog og pluginimport. Et eksternt katalog-API er foreløpig et forslag. Dokumentet kan brukes som grunnlag for utviklerseksjonen på hjemmesiden.

## Produktmodell

AuraBox og AuraOS finner filmer og serier og lar brukeren velge hvor de skal spilles. AuraStore samler de innebygde Aura-modulene, en offisiell katalog og plugins brukeren legger til selv. Den samme appen kan fungere med installerte strømmeapper, brukerens egne medieservere, AuraCore og andre kilder.

| Type | Hvordan den legges til | Eksempel |
| --- | --- | --- |
| Innebygd modul | Aktiveres med eksisterende modulbryter. Appen eier funksjonen og viser eventuelle krav. | AuraAmp, AuraSports. |
| Offisiell plugin | Velges fra en Aura-kontrollert katalog. Installeres med samme manifest og klient som andre JSON-plugins. | Åpen demonstrasjonskilde, AuraLive / IPTV og AuraHome (smarthjem, krever AuraCore). |
| Egen plugin | Administrator importerer en HTTPS-lenke til manifestet i appen. QR-kode kan brukes som transport for samme lenke. | En tjeneste brukeren selv drifter, eller en uoffisiell plugin fra en tredjepart. |

En plugin kan starte med statiske JSON-filer eller generere svar dynamisk. AuraBox kjører ingen plugin-kode. Merket **Offisiell** kommer fra Aura-katalogen eller appens innebygde register. Et importert manifest kan ikke tildele seg dette merket.

## API-er vi har i dag

| Grensesnitt | Hva vi har | Hva AuraStore bør bruke det til |
| --- | --- | --- |
| TMDB og JustWatch | AuraBox henter metadata, eksterne ID-er og tilgjengelighet per land. TV-oppslaget bruker i dag `NO`. | Behold TMDB som hovedkatalog og send eksisterende tittel-ID-er til plugin-resolveren. Bruk en eksplisitt regioninnstilling når tilgjengelighet skal vises utenfor Norge. |
| Android TV | TV matcher leverandør-ID og appnavn mot synlige Leanback-apper. Knappen bruker leverandørlogo og åpner strømmeappen med dens launcher-intent. | Behold «Watch now on» først når leverandøren er tilgjengelig og appen er installert. Merk kjøp og leie tydelig. Bruk lenke til selve tittelen når en verifisert leverandørlenke finnes. |
| Plex, Jellyfin og Emby | Innebygde klienter matcher titler, sesonger og episoder og åpner avspilling med innlogget medieserverkonto. | Behold dem som innebygde kilder. Bruk eksisterende innlogging og avspilling. |
| AuraCore | Tilbyr blant annet profilsynk, backup og smarthjem. AuraStreams er fjernet. | Behold eksisterende AuraCore-funksjoner. Avspillingskilder legges til i AuraStore eller som en egen medieserver. |
| UltraMax | Innebygd AuraStore-plugin med brukerens egen kode. Oppslag bruker IMDb-ID og, for serier, sesong og episode. | Bruk UltraMax etter en matchende medieserver. Bryteren bevarer lagret kode når pluginen er slått av. |
| Stremio og Nuvio | Stremio beskriver manifest, katalog, metadata og strømmer som separate HTTP-ressurser. NuvioTV kan installere Stremio-kompatible tillegg. | Importer brukerens eget Stremio-manifest på desktop, Android-nettbrett og TV. |

TMDBs leverandørdata opplyser om tilgjengelighet og tilbudsform. De gir ingen garanti for at et abonnement inkluderer tittelen eller at en bestemt episode kan åpnes direkte. Vis JustWatch-kreditering der tilbudene vises, og skill mellom «Åpne app» og direkte avspilling der det er relevant. [TMDB for film](https://developer.themoviedb.org/reference/movie-watch-providers) · [TMDB for TV](https://developer.themoviedb.org/reference/tv-series-watch-providers) · [TMDBs eksterne ID-er](https://developer.themoviedb.org/reference/movie-external-ids) · [Androids pakkevisibilitet](https://developer.android.com/training/package-visibility)

Stremio-adapteren bruker manifestets `stream`-ressurs og støtter IMDb-ID og deklarert `tmdb:`-prefiks. For episoder sendes seriens IMDb-ID sammen med sesong og episode. Den støtter offentlige HTTPS-kilder i MP4 eller Matroska, inkludert omdirigeringer som går gjennom den samme domenesjekken. En bruker kan importere sin egen konfigurerte AIOStreams-manifestlenke. AuraStore skiller slik en brukers valgte kilde fra de offisielle, innebygde pluginene. På desktop, Android-nettbrett og TV er både filmkilder og deklarerte sider tilgjengelige. iPad har UltraMax, AuraIPTV og import av HTTPS-manifester med sider. Eksterne film- og seriekilder fra manifester er foreløpig begrenset til JVM-versjonene. [Stremio-protokollen](https://stremio.github.io/stremio-addon-sdk/protocol.html) · [AIOStreams' installasjonsguide](https://github.com/Viren070/AIOStreams/blob/main/packages/docs/content/docs/configuration/setup.mdx)

## AuraStore JSON v1

Tre dokumenttyper har hvert sitt formål. **Katalogen** velger hva butikken viser. **Manifestet** forteller hva en installert plugin støtter. **Kildesvaret** forteller hva spilleren kan åpne for tittelen brukeren ba om. Bruk JSON Schema Draft 2020-12 når de maskinlesbare skjemaene publiseres. [JSON Schema Draft 2020-12](https://json-schema.org/draft/2020-12)

### Manifest

`GET https://plugin.example/manifest.json` returnerer følgende eksempel. `.example` er plassholder for utviklerens eget domene.

```json
{
  "schemaVersion": 1,
  "id": "org.example.open-films",
  "version": "1.0.0",
  "name": "Open Films",
  "publisher": "Example Studio",
  "description": "Demonstrasjonskilder for åpne filmer.",
  "capabilities": {
    "streams": {
      "path": "/v1/streams",
      "mediaTypes": ["movie", "episode"],
      "idNamespaces": ["tmdb", "imdb"],
      "mediaOrigins": ["https://media.example"]
    }
  }
}
```

| Felt | Regel for v1 |
| --- | --- |
| `schemaVersion` | Påkrevd heltall. Bruk `1` i første kontrakt. |
| `id`, `version` | Stabil ID med omvendt domenenavn og en SemVer-versjon for utgivelsen. En installasjon identifiseres av ID og manifestets HTTPS-origin. |
| `name`, `publisher`, `description` | Påkrevd ren tekst. Utgivernavnet i et egenimportert manifest er selvoppgitt. |
| `capabilities.streams.path` | Påkrevd relativt til origin, med innledende `/`. Ingen URL-skjemaer, ekstern host, query eller fragment. |
| `mediaTypes`, `idNamespaces` | Påkrevde, ikke-tomme lister. V1 godtar `movie` og `episode`, og `tmdb` og `imdb`. |
| `mediaOrigins` | Påkrevd liste over eksakte HTTPS-origins for mediefiler. Nye origins krever aksept ved oppdatering. |

### Sider og menyikoner

Legg til `aura.page` i et AuraStore- eller Stremio-manifest for å vise et menypunkt etter installasjon. Siden følger aktiv profil. Avinstallering fjerner menypunktet.

```json
{
  "page": {
    "enabled": true,
    "route": "trailers",
    "title": "Trailers",
    "icon": "Movie",
    "layout": "catalog_rows",
    "order": 50,
    "path": "/aura/trailers.json"
  }
}
```

Plasser objektet ovenfor under nøkkelen `aura`. Bruk små bokstaver, sifre, bindestrek eller understrek i `route`, med en bokstav først. Tillatte ikoner er `Apps`, `TV`, `Sensors`, `Movie`, `Music`, `Sports`, `Star` og `Home`. `order` er et heltall fra 0 til 1000 (standard 100).

`path` peker på JSON hos manifestets origin. En Stremio-plugin kan alternativt deklarere en katalog med `id` lik `route`. Appen henter da `catalog/{type}/{id}.json` relativt til mappen der manifestet ligger.

Side-JSON kan inneholde `description` og en liste `items`. Hvert element har `title` og kan ha `description`, `image`, `stream` og `group`. Angi bilde og strøm med sti på samme origin. Stremio-kataloger kan returnere `metas` med `name` og `poster`. `catalog_rows` fordeler elementer i horisontale rader etter `group`. `grid` viser kort i rutenett. `channels_epg` viser kanalkort med kategorier og feltene `now` og `next` for programinformasjon. Et element med gyldig `stream` kan åpnes i avspilleren.

AuraIPTV bruker sin egen kanal- og programguide med M3U/M3U8, Xtream og HDHomeRun fra brukerens profil.

AuraHome (`no.aura.home`) er smarthjem fra AuraCore som offisiell plugin. AuraBox tegner siden selv (rom, lys, scener, kameraer og ringeklokke), og manifestet legger bare til menypunktet og fanen under **Innstillinger → Plugins**, der varsel fra ringeklokken slås av og på per profil. Bare den offisielle manifestadressen kan bruke ID-ene til AuraIPTV og AuraHome. Den gamle modulbryteren AuraHome er borte: der den var på og enheten allerede var koblet til AuraCore, installeres pluginen én gang for hovedprofilen. AuraAmp får ikke smarthjem; det kommer i en egen mobilapp.

### Oppslag

`GET /v1/streams?type=movie&tmdbId=10378&imdbId=tt1254207` er et filmoppslag. Ett ID-felt er nok. Klienten sender bare en ID-type pluginen støtter. En filmforespørsel bruker filmens ID. En episodeforespørsel bruker seriens ID og krever `season` og `episode` som positive heltall, for eksempel `type=episode&tmdbId=123&season=2&episode=4`. Ved manglende ID hopper klienten over pluginen. AuraBox gjør ID-oppslaget selv og sender aldri intern profil-ID.

Svar ved treff, med `Content-Type: application/json`:

```json
{
  "streams": [
    {
      "id": "demo-1080p",
      "label": "Demo · 1080p",
      "url": "https://media.example/demo-1080p.mp4",
      "contentType": "video/mp4",
      "height": 1080
    }
  ]
}
```

`id`, `label`, `url` og `contentType` er påkrevd per kilde. `id` er unik i svaret. `height` er valgfri bildekvalitet i piksler. Første versjon støtter direkte HTTPS-video med MP4. HLS, DASH og undertekster vurderes etter at spillerne kan håndheve samme regler for hver underforespørsel.

| HTTP-svar | Klientens handling |
| --- | --- |
| `200` med `{"streams":[]}` | Registrer at pluginen ikke har en kilde for tittelen. |
| `200` med kilder | Valider hver kilde og vis gyldige treff med avsendernavn. |
| `400` eller `404` | Registrer feil i oppslag eller rute og gå videre. |
| `429` | Respekter `Retry-After` dersom oppgitt. Gå videre i den aktive avspillingen. |
| `5xx`, tidsavbrudd, ugyldig JSON | Gå videre til neste kilde. Vis en kort forklaring hvis brukeren åpner pluginens status. |

### Offisiell katalog

Aura drifter katalogen som en egen JSON-ressurs som kan publiseres sammen med hjemmesiden. Denne katalogen har ingen rolle i egenimporterte plugins. Appen beholder den sist godkjente katalogen lokalt og kan bruke installerte plugins når butikken er utilgjengelig.

```json
{
  "schemaVersion": 1,
  "entries": [
    {
      "kind": "builtin-module",
      "id": "aura.home",
      "requires": ["auracore"]
    },
    {
      "kind": "json-plugin",
      "id": "org.example.open-films",
      "manifestUrl": "https://plugin.example/manifest.json"
    }
  ]
}
```

Appen kjenner innebygde modul-ID-er og de faktiske kravene deres. Katalogen kan liste dem, mens selve aktiveringen går via de eksisterende innstillingene. For katalogplugins må manifestets ID samsvare med katalogoppføringen.

## Kildevalg, profiler og nettverk

1. På TV får en tilgjengelig installert strømmeapp egen primærknapp. Velger brukeren **Se nå** i AuraBox, går spilleren gjennom matchende medieserver → UltraMax → aktiverte plugins i valgt rekkefølge. Brukeren kan også åpne kildevelgeren direkte. Oppslag starter ved avspilling eller når brukeren åpner kildevelgeren, slik at vanlig surfing ikke sender tittellister til tredjepart.
2. Administrator installerer og fjerner plugins. Vis HTTPS-origin, selvoppgitt utgiver, hvilke ID-er som sendes, og hvilke medie-origins som godkjennes før aktivering. Bruk eksisterende profilfilter før oppslag og før avspilling. Egenimporterte kilder er av som standard for barne- og ungdomsprofiler.
3. Pluginen får tittel-ID og eventuell sesong og episode. AuraBox-profil, historikk, IP-adresse fra andre enheter og kontoopplysninger deles ikke av appen. En ekstern tjeneste vil se nettverksadressen til klienten som kobler til. En plugin som trenger en kode eller nøkkel, bruker det brukeren har lagret for akkurat den pluginen.
4. Bare offentlige HTTPS-origins tillates for egenimport i v1. Valider hver tilkobling, inkludert DNS-svar og omdirigeringer, og avvis lokale og reserverte adresser. Mediefiler fra AuraStore JSON v1 må ligge på en godkjent medie-origin. Ved Stremio-import godkjenner brukeren at manifestet kan returnere mediefiler fra offentlige HTTPS-origins. Dette må håndheves både når klienten henter JSON og når hver spiller åpner en mediefil. Bruk tids-, svar- og kildegrenser og hold URL-spørringer ute av loggene. Lokale servere går gjennom de eksisterende Plex-, Emby-, Jellyfin- og AuraCore-integrasjonene.

## Plugininnstillinger og AuraSync

AuraStore brukes til installasjon og fjerning. **Innstillinger → Plugins** viser en egen fane for hver installerte plugin. Her konfigureres blant annet UltraMax, AuraStreams og AuraIPTV.

Installasjoner og innstillinger lagres per profil i appens sikre lagring. De følger profilen ved backup og gjenoppretting til AuraCore, ved lokal deling og ved autosynk mellom tilknyttede enheter. Automatisk synk til AuraCore bruker profilpreferansen `aurabox.plugins.v1`. Endringer flettes per innstillingsfelt, og en sletting følger med videre. Bryteren for lokale utviklerplugins gjelder per enhet.

## Innføring og publisering

1. Lag maskinlesbare skjemaer og kontraktstester for manifest, kildeforespørsler og kildesvar. Start med en demonstrasjonskilde for åpent lisensiert video og sjekk både film og episode.
2. Legg register, validering og kildemodell i delt kode. Koble til [TV-spilleren](tv/src/main/java/no/aura/launcher/Playback.kt) og [desktop-/nettbrettspillerens resolver](shared/src/commonMain/kotlin/no/aura/box/jvm/JvmExtensions.kt). Behold dagens [TV-knapp for strømmeapper](tv/src/main/java/no/aura/launcher/TitleDetails.kt) og test kildevalg uten AuraCore.
3. Test installasjon, fjerning, tomme svar, tidsavbrudd, sperrede medie-origins og profiltilgang på TV, nettbrett og desktop. Bekreft hele pluginflyten uten AuraCore. Test Stremio-kompatibilitet mot brukerens eget oppsett før den dokumenteres som testet.
4. Publiser utviklerguiden, eksemplene og de versjonerte skjemaene på Aura-hjemmesiden når kontrakten er implementert. Hjemmesiden kan senere vise den offisielle katalogen og en QR-kode til hver manifestlenke. Manuell import skjer fortsatt i appen.
