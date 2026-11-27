# Home, AuraSports og AuraAmp – konsistent navigasjon og innhold

## Hensikt

AuraOS skal vise mer relevant innhold på Home uten at brukeren må åpne hver del av systemet. Samtidig skal sortering, fokus og handlingsknapper oppføre seg likt i Film/serier, Min liste, AuraAmp og AuraSports.

## Mål

- Home viser inntil 10 unike «Fortsett å se»-elementer fra AuraOS, Android/Google TV og Simkl i en fullbredde 16:9-rad.
- En egen 16:9-rad under «Fortsett å se» viser AuraAmp-spillelister mottatt gjennom AuraConnect.
- Home viser en kompakt kampwidget for favorittlaget når en relevant kamp finnes.
- Sportinnstillinger lar brukeren søke i Sportmonks etter ligaer og lag og lagre flere favoritter.
- AuraSports prioriterer favorittligaer og favorittlag, viser kampens tilbydere direkte på kampkortet og åpner den installerte tilbyderappen når logoen velges.
- AuraAmp-minispilleren og filtrene på tvers av appen får ett konsistent, lett og fjernkontrollvennlig uttrykk.
- Min liste kan filtreres mellom Film og TV.

## Ikke-mål

- AuraOS skal ikke gjette hvilken strøm inne i en tilbyderapp som skal åpnes når appen ikke tilbyr en dokumentert deep link.
- Denne endringen bygger ikke en egen EPG eller live-TV-katalog.
- Favoritter skal ikke synkroniseres til en ekstern konto i denne fasen.

## Valgt løsning

### Home

«Fortsett å se» bruker de allerede sammenslåtte kildene, dedupliserer som i dag og avgrenser presentasjonen til 10 elementer. Raden får hele innholdsbredden. Sportswidgeten flyttes ut av raden, slik at den ikke reduserer plassen til videokortene.

AuraAmp-spillelister leses fra eksisterende `AmpConnections.playlists` og vises som 16:9-kort med samme coverlogikk som på AuraAmp-siden. Raden skjules når hovedprofilen ikke har noen spillelister.

Sportswidgeten velger først en kamp med et favorittlag, deretter en kamp fra en favorittliga. Hvis ingen favorittkamp finnes, skjules widgeten i stedet for å vise tilfeldig innhold.

Når flere favorittkamper finnes, prioriteres direktekamp først, deretter nærmeste kommende avspark og til slutt nyeste ferdige kamp. Favorittlag prioriteres foran en kamp som bare matcher favorittliga.

### AuraSports

Sportmonks brukes som sannhetskilde. Innstillinger tilbyr to separate søk: liga og lag. Søk bruker Sportmonks sine søkeendepunkter og lagrer ID, navn og logo lokalt. Favoritter kan fjernes igjen uten nettverk. Kampoversikten dekker tre dager bakover, i dag og sju dager fremover; direktekamper oppdateres hvert minutt, mens terminlisten caches i fem minutter.

Dagens store «Tilbydere»-knapp i heroen fjernes. Hvert kampkort henter tilbyderne ved behov og viser en horisontal rad med rene kanal-/applogoer uten bakgrunn. En logo er klikkbar når en tilsvarende Android TV-app er installert; ellers vises den dempet som informasjon. Koblingen bruker en vedlikeholdt alias-/pakkemapping for kjente tjenester som TOD, TV 2 Play, Viaplay, NRK og Max, med trygg navnematching som reserve. Kampkortet beholder en egen detaljhandling bare dersom flere tilbydere eller feilmeldinger må vises.

Filterrekkefølgen blir «Alle», «Direkte», «Kommende», «Resultater». Valgt filter er hvitt, øvrige er transparente med hvit tekst og diskret kontur, samme mønster som på videosiden.

### AuraAmp

Topplinjen bruker kompakte runde ikonknapper: Oppdag, Spillelister, Bibliotek, Søk og AuraConnect. Valgt område er hvitt; øvrige er transparente. AuraConnect bruker en enhets-/telefonmarkør uten tekst. Skjermsparer fjernes fra topplinjen.

Minispilleren beholder sporinformasjon og transportkontroller. «Åpne spiller» erstattes med et utvid-ikon, kø vises kun som køikon, og skjermsparer får et eget ikon ved siden av utvid. Disse handlingene har ingen pillebakgrunn, men får oransje ikon/fokusmarkør ved fokus. Ned-navigasjon fra innhold skal fortsatt lande på minispilleren.

### Min liste

Min liste får filterne «Alle», «Film» og «TV». Likes-siden beholder samme filtermulighet for konsistens. Filtrering skjer på den lagrede `TitleRef`-typen før TMDB-oppslag. Dermed er resultatet korrekt for hele listen uten ekstra katalogkall eller migrering av lagringsformatet.

## Fokus og visuell regel

- Valgte filtre: hvit flate, mørk tekst, 10 dp radius.
- Ikke-valgte filtre: transparent flate, hvit tekst og diskret hvit kontur.
- Fokus: oransje kontur eller oransje ikon, uten ekstra mørk fokusboks.
- Tilbyderlogoer: ingen egen bakgrunnsflate; kun logo, fokusmarkør og valgfri kort etikett ved behov.
- Alle nye rader skal kunne nås og forlates med vanlig D-pad uten diagonale hopp til sidemenyen.

## Data og lagring

- Favorittligaer og -lag lagres i `aura_football` som JSON med Sportmonks-ID, navn og logo-URL.
- API-nøkkelen forblir i Android Keystore.
- Sportmonks-søk bruker headerautentisering og logger aldri nøkkel eller full forespørsels-URL.
- Tilbyderoppslag caches per kamp for å unngå nytt kall ved hvert fokusbytte.
- AuraAmp-spillelister gjenbruker eksisterende lokal lagring; ingen ny kopi av spillelistene opprettes.

## Feiltilstander

- Tomt/for kort sportssøk starter ikke nettverkskall.
- Manglende Sportmonks-dekning gir en rolig statusmelding og lar eksisterende favoritter beholdes.
- En tilbyder uten installert app er synlig, men kan ikke aktiveres.
- En avinstallert tilbyderapp fjernes ikke fra Sportmonks-data; den vises bare som utilgjengelig.
- Tom Amp-spilleliste-rad og tom favorittwidget skjules på Home.

## Vurderte tilnærminger

1. **Søk i Sportmonks og lagre favoritter – valgt.** Gir tilgang til hele abonnementets dekning og skalerer uten en vedlikeholdt hardkodet liste.
2. **Fast liste med populære ligaer og lag.** Raskere å bygge, men blir regionsavhengig, foreldet og begrenser brukerens valg.
3. **Bare favoritter fra dagens kamper.** Krever færre endepunkter, men gjør det umulig å velge lag uten kamp den aktuelle dagen.

Den valgte løsningen bruker Sportmonks sine offisielle søkeendepunkter og eksisterende lokale sikkerhets-/lagringsmønster i AuraOS.

## Verifisering

- Enhetstester dekker deduplisering/avgrensning til 10, favorittlag/-liga-prioritering, søkeparsing og Film/TV-filtrering.
- Debug-bygg og hele enhetstestsuiten skal være grønn.
- Manuell 1080p-emulatortest dekker D-pad mellom Home-rader, Amp-minispiller, sportssøk, favorittvalg, tilbydersnarvei og Min liste-filter.
- Sluttbygget installeres kun på emulator med mindre brukeren senere ber om fysisk TV.
