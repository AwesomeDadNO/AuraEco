# AuraOS v2.0.1 – Editorial TV Design

## Intent

AuraOS skal bruke TV-flaten som en redaksjonell underholdningsopplevelse, ikke som en katalog full av filterknapper. Innhold skal være hovednavigasjonen: én tydelig hero, horisontale hyller med klare formål og konsistent fokusoppførsel.

## Valgt retning

- Behold AuraOS sin kompakte ikonmeny og eksisterende toppfelt.
- Bruk én stor, stabil bakgrunnshero på hver videoside. Heroen crossfader når fokus flyttes mellom relevante titler, uten å endre sidens høyde eller flytte hyllene.
- Ordinære film- og seriekort beholder 2:3. Fortsett å se, sport og sjangerinnganger bruker 16:9.
- Filtre erstattes av kuraterte hyller. Sjangere blir 16:9-innganger som åpner innholdet, ikke en permanent rad med pilleknapper.
- Alle nye flater bruker 10 dp radius. Fokus vises med AuraOS-oransje kant/indikator og skal ikke endre kortets mål.

## Populært og nytt

- Hero viser nummer én fra aktiv redaksjonell strøm.
- Ingen sjanger- eller medietypefiltre.
- Hylle: Populært nå – filmer, inntil 20.
- Hylle: Populært nå – serier, inntil 20.
- Hylle: Nye filmer, inntil 20.
- Hylle: Nye serier, inntil 20.

## Filmer og TV-serier

Begge sidene bruker samme struktur, men henter kun sin egen medietype:

1. Aura Recommended hero med én anbefaling.
2. «For deg» / «Se dette neste», inntil 15 titler.
3. «Fortsett å se», de 15 nyeste uferdige titlene av riktig type, i 16:9.
4. «Dagens utvalg», inntil 15 titler.
5. «Nylig fra Plex/Emby/Jellyfin», inntil 15, bare når en tilkoblet videoserver leverer innhold.
6. Kuraterte sjangerhyller, blant annet komedie, dokumentar, western og gangster.
7. En 16:9 sjangerinngang kan åpne en full sjangerhylle uten å gjøre hovedsiden til en filtervegg.

## Home og sport

- Gjenopprett den store bakgrunnsheroen som følger fokusert film/serie.
- Den tidligere, ekspanderende hero-raden skal ikke tilbake.
- AuraSports-widgeten ligger til høyre for Fortsett å se og bruker 16:9.
- Sportskortet viser lag, klokkeslett/status og ikoner for tilgjengelige strømmeapper uten ikonbakgrunn.

## Spillere

- Amp og video deler visuelt kontrollspråk: mørk, avrundet kontrollflate, sirkulære transportkontroller og progresjon rundt play/pause.
- Video beholder eksisterende Media3-funksjoner, men høyttalerknappen åpner «Lyd og språk».
- Egen undertekstknapp åpner undertekstvalg.
- Egen innstillings-/kildefilknapp åpner avspiller- og kildevalg for UltraMax.
- Alle spillerflater bruker 10 dp radius i stedet for 22–25 dp.

## Innstillinger og navigasjon

- Tekstfelt er klikkbare TV-rader. Klikk åpner en stabil redigeringsdialog med tastatur; hovedvinduet må ikke endre mål eller rulle når feltet åpnes.
- Når brukeren går til sidemenyen, skal fokus lande på menyelementet for siden som er åpen, ikke på toppen.
- AuraAmp, AuraSports og AuraLive kan slås av/på under Moduler.
- Skjulte moduler fjernes fra meny, Home-widgeter og søk/innhold der det er relevant.
- Medieserverikonet vises bare når minst én tilkoblet Plex-, Emby- eller Jellyfin-konto har videobibliotek. AMC/AuraMusic teller ikke som videoserver.

## Feiltilstander

- Manglende TMDB-data viser en rolig feilmelding og «Prøv igjen», uten at fokus forsvinner.
- Tom Fortsett å se-hylle kollapser uten å etterlate et stort tomrom.
- En utilgjengelig medieserver skjuler kun serverhyllen etter bekreftet feil; resten av siden skal fortsette å virke.
- Deaktivering av aktiv modul sender brukeren trygt til Home og oppdaterer menyen umiddelbart.

## Ikke en del av v2.0.1

- Ny anbefalingsmotor utover eksisterende TMDB/Simkl/historikkgrunnlag.
- Endring av avspillingsprotokollene til UltraMax, Plex, Emby eller Jellyfin.
- Automatisk installasjon på TV. Bygging og installasjon er separate handlinger.

