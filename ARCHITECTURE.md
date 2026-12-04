{\rtf1\ansi\ansicpg1252\cocoartf2870
\cocoatextscaling0\cocoaplatform0{\fonttbl\f0\fswiss\fcharset0 Helvetica;}
{\colortbl;\red255\green255\blue255;}
{\*\expandedcolortbl;;}
\paperw11900\paperh16840\margl1440\margr1440\vieww11520\viewh8400\viewkind0
\pard\tx720\tx1440\tx2160\tx2880\tx3600\tx4320\tx5040\tx5760\tx6480\tx7200\tx7920\tx8640\pardirnatural\partightenfactor0

\f0\fs24 \cf0 # AuraSystems \'96 Arkitekturkontrakt (\'c9n protokoll, modul\'e6r oppbygging)\
\
## 1. Kjerneprinsipp\
All kommunikasjon mellom apper og enheter i Aura-\'f8kosystemet skjer utelukkende gjennom **AuraConnect**.\
Funksjoner som **AuraSync**, **AuraPlay**, **AuraRemote**, **AuraBackup**, **AuraMusicCompanion** og **AuraMediaCompanion** er **moduler** som registreres opp\'e5 AuraConnect \'96 aldri egne protokoller, egne porter eller separate paringsl\'f8p.\
\
## 2. Rollene i treet\
- **AuraConnect (`AuraConnect/core`)**: Eneste lag for mDNS/Tailscale-oppdagelse, P-256 ECDH + AES-256-GCM paring, transport og meldingsruting.\
- **AuraCore (`AuraCompanion/AuraCore`)**: Companion-server i Go som kj\'f8rer AuraConnect i `core`-rolle med persistent SQLite-lagring og server-moduler.\
- **Klient-apper (`AuraAmp`, `AuraBox`, m.fl.)**: Ren UI og lokal medieavspilling. Klientapper skal aldri inneholde egen paringskode, egne SSE-klienter eller direkte HTTP-klienter mot AuraCore utenom AuraConnect.\
\
## 3. Regler for kode og opprydding\
1. **Ingen legacy-lag:** Gamle endepunkter, dupliserte gateways og gamle kommandoprefikser skal slettes ved refaktorering, ikke beholdes som bakoverkompatibilitets-wrappere.\
2. **Enkelttilkobling:** Maks \'e9n mDNS-tjeneste (`_auraconnect._tcp`) og \'e9n aktiv hendelses-/meldingskanal per tilkoblet node.\
3. **Nye moduler:** Nye funksjoner (f.eks. `AuraSports` eller `AuraMediaCompanion`) implementeres som en ny modul-kontrakt i `AuraConnect/core` og en tilsvarende handler i `AuraCore`.}