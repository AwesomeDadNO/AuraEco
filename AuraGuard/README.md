# AuraGuard 0.1

Første leveranse er en selvstendig Go-pakke for gjensidig autentisert transport og verifisering av enhetsidentitet. AuraCore, AuraConnect og klientappene kobles på i en senere fase.

## Transport

- Bruk TLS 1.3 med Go sin X25519MLKEM768-gruppe som eneste tillatte nøkkelutveksling. Bruk separate sertifikatroller for klient og server, og slå av sesjonsgjenopptak i denne versjonen.
- Bekreft serverens sertifikatkjede og vertsnavn. Kontroller også SHA-256 av serverens offentlige nøkkel mot en pin mottatt over en autentisert paringskanal. Ha et eksplisitt oppsett for pinbytte.
- Krev gyldig klientsertifikat fra en dedikert enhets-CA og en aktiv enhetsidentitet i enhetsregisteret før en framtidig HTTP- eller WebSocket-tjener får håndtere forespørselen.
- Foretrekk en ny autentisert forbindelse ved utløp av 15-minuttersgrensen. Hvis AuraConnect senere trenger kryptering på meldingsnivå, må wire-spesifikasjonen binde retning, sesjon, epoke og sekvensnummer til AAD og bruke separate trafikk­nøkler. Oppdater mottakssekvens først etter vellykket autentisering. Test begge retninger og parallelle kall.
- ML-DSA-65 for langsiktig enhetsidentitet skal spesifiseres og testes separat. Hybrid nøkkelutveksling alene gir ingen ML-DSA-signering.

## Oppdagelse og beskyttelse ved innpass

Bruk bare en offentlig nodeidentifikator eller hash som appmetadata i mDNS. Selve mDNS-oppslaget eksponerer nettverksadressen som trengs for å etablere LAN-forbindelsen. Bruk en avgrenset, tidsbegrenset rate limiter for uautentiserte kilder. Enhetskarantene må knyttes til en identitet som er kryptografisk bekreftet. Tre feil med et selvoppgitt node-ID skal aldri kunne stenge ute en annen enhet.

## Senere klient- og butikktilkobling

- Velg maskinvareforankrede signeringsnøkler per plattform etter hva enheten faktisk støtter. Dokumenter eventuelle fallbacks. FFI kan dele protokolllogikk, mens OS-et bør eie de langsiktige nøklene.
- Bind QR eller PAKE-paring til servernøkkelen og den konkrete paringsøkten. Test nøkkelbytte og tilbakekalling.
- Signer eksakte manifestbytes og bind hver pluginpakke til en signert hash. Avvis ukjent signeringsnøkkel, modifisert pakke og tilbakeføring til en sperret versjon.
- Bruk plattformens hemmelighetslager og hold klartekst så kort som mulig. Absolutt null lekkasje eller sikker sletting av alle kopier i forvaltet minne kan ikke garanteres.

## Tester før integrasjon

Kontroller gyldig gjensidig TLS, feil pin, feil vertsnavn, ukjent klient-CA, manglende klientsertifikat, tilbakekalt enhet og manglende støtte for hybrid nøkkelutveksling. Bruk negative tester for meldingsreplay og ugyldig AAD hvis meldingskryptering innføres. Gjennomgå paring, nøkkelbytte og tilbakekalling før klientene kobles på.
