{\rtf1\ansi\ansicpg1252\cocoartf2870
\cocoatextscaling0\cocoaplatform0{\fonttbl\f0\fswiss\fcharset0 Helvetica;}
{\colortbl;\red255\green255\blue255;}
{\*\expandedcolortbl;;}
\paperw11900\paperh16840\margl1440\margr1440\vieww11520\viewh8400\viewkind0
\pard\tx720\tx1440\tx2160\tx2880\tx3600\tx4320\tx5040\tx5760\tx6480\tx7200\tx7920\tx8640\pardirnatural\partightenfactor0

\f0\fs24 \cf0 # AuraOS Roadmap v1\
**Opprettet:** 5. desember 2026  \
**Grunnmur:** `AuraCore` + `AuraGuard` (PQC E2E) + `Sentinel Jarvis` + `AuraConnect` (SQLite WAL / P2P)\
\
---\
\
## Fase 1: Kjerne, Fjernstyring & Smarthus\
1. **Fullf\'f8re `AuraRemote`**\
   - D-pad/peker-navigasjon, tekstinput/tastatur, volum/CEC-styring og hurtigstart av apper mot `AuraBox` og `AuraAmp`.\
   - Lav-latens transport over `AuraConnect` + `AuraGuard`-sesjon med sanntids QoS-prioritering fra `Sentinel Jarvis`.\
2. **`AuraHome`**\
   - Lokal-f\'f8rst smarthus-klient knyttet til `AuraCore` (Matter, Google Home og lokale enheter).\
   - E2E-kryptert lokal ruting av kamerastr\'f8mmer, d\'f8rl\'e5ser og sensorer gjennom `AuraCore` og `Sentinel Jarvis`.\
   - Automatiske scener p\'e5 tvers av \'f8kosystemet (f.eks. *Kinomodus* som demper lysene n\'e5r `AuraBox` starter avspilling).\
\
---\
\
## Fase 2: Personlig Sky & Familiedeling p\'e5 `AuraCore`\
3. **`AuraMemo` (Notater, Memo, Kalender & P\'e5minnelser)**\
   - Markdown-notater, raske sjekklister/handlelister, felles/privat kalender og gjentakende p\'e5minnelser.\
   - Lokal `SQLite` (WAL) p\'e5 hver klient med kryptert synkronisering mellom alle brukere tilkoblet samme `AuraCore`-server via `AuraConnect`.\
4. **`AuraDisk` / `AuraPhotos` & `AuraBackup`**\
   - Automatisk bakgrunnsbackup av kamerarull og mapper fra mobil og PC til `AuraCore`-serveren over lokalnett/P2P.\
   - Lokalt bildegalleri med tidslinje og kryptert deling mellom medlemmer p\'e5 samme Core-server.\
   - Integrert med `Sentinel Jarvis` (`backupThrottled`) slik at opplasting automatisk strupes under aktiv str\'f8mming i `AuraBox` eller `AuraAmp`.\
\
---\
\
## Fase 3: Sosial Opplevelsesmotor\
5. **`AuraDiscovery` (Datenight, Film/Serie & Vennekveld)**\
   - Sosial planlegger for **par** og **venner** (valg mellom *Hjemmekveld*, *Kino*, *Ute p\'e5 byen/aktivitet*, eller *Lavterskel tur/kaffe*).\
   - Synkronisert \'abSwipe & Match\'bb-\'f8kt for filmer og serier (koblet til TMDB- og `AuraBox`-katalogen) som finner felles treff i sanntid.\
   - Kombo-forslag (aktivitet + mat/stemning + film) med ett-trykks eksport til `AuraMemo`-kalenderen og direkte avspilling p\'e5 `AuraBox`.}