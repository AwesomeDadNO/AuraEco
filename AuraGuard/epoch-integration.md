# Integrasjon av nøkkelbytte

Prototypen bruker én TLS-exporter per autentisert forbindelse. En 8-bytes
big-endian epoch går foran v1-pakken. Epoch inngår i AAD før de øvrige
metadataene. Hver epoch har egne nøkler og sekvenstellere i begge retninger.

AuraCore koordinerer nøkkelbyttet. Bruk autentiserte kontrollmeldinger for å
forberede neste epoch på begge sider og bekrefte den før koordinatoren bytter
sender. Mottakeren kan lese den forberedte epochen mens den bekrefter byttet.
Etter bytte kan den lese den forrige epochen i tre sekunder innenfor dens
ordinære utløp og pakkegrense. Ved tapt bekreftelse stenger transporten
forbindelsen før den harde grensen og foretar et nytt autentisert håndtrykk.

Det eksisterende AuraCore-endepunktet bruker HTTPS med token, HTTP-kall og SSE.
Direkte AuraConnect mellom enheter bruker en annen transport. Prototypen
forutsetter at klient og tjener eier det samme TLS-håndtrykket fra ende til
ende. Før den kan aktiveres, må vi ha en klient og et avgrenset endepunkt som
deler disse forutsetningene.

Enhetsregisteret må lagre nøkkelfingeravtrykket ved autentisert paring. Ved
tilbakekalling skal registeret avvise senere håndtrykk og kansellere aktive
forbindelser knyttet til fingeravtrykket. Transporten må lukke nettverksforbindelsen
og kalle Close på tilhørende nøkkeltilstand. Close nullstiller den lagrede
exporter-hemmeligheten. Go gir ingen garanti for overskriving av alle interne
kopier av utvidede krypteringsnøkler.
