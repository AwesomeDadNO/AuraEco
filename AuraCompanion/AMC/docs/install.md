# Slik starter du AMC

AMC (AuraMusic Companion) er én fil. Den skal ikke installeres: du starter den, og admin-siden åpner seg i nettleseren.

## Windows

1. Last ned `AMC-…-Windows-x64.exe`. Har du en ARM-PC, som Surface Pro X eller Copilot+, tar du `ARM64`.
2. Dobbeltklikk filen.
   - Første gang kan Windows si «Windows beskyttet PCen». Trykk **Mer info** og så **Kjør likevel**.
   - Når Windows-brannmuren spør, velger du **Private nettverk** og trykker **Tillat**. Ellers finner ikke appene AMC.
3. Et svart vindu åpnes, og admin-siden kommer opp i nettleseren. Vinduet må være åpent så lenge AMC skal kjøre.

## Mac

1. Last ned `AMC-…-macOS.zip` og dobbeltklikk den. Du får `AMC.app`. Flytt den gjerne til Programmer.
2. Første gang høyreklikker du `AMC.app` og velger **Åpne**, og så **Åpne** igjen.
   - Hvis macOS bare sier at appen ikke kan åpnes, går du til **Systeminnstillinger → Personvern og sikkerhet** og trykker **Åpne likevel**.
3. Admin-siden kommer opp i nettleseren. AMC vises ikke i Dock. Den kjører i bakgrunnen til du stopper den.
4. Når macOS spør om AMC får finne enheter på lokalnettet, svarer du **Tillat**.

## Linux (og Raspberry Pi)

1. Last ned riktig fil:
   - `Linux-x64` for vanlige PCer;
   - `Linux-ARM64` for Raspberry Pi 4/5 med 64-bit OS;
   - `Linux-ARMv7` for eldre Pi.
2. Pakk ut og start:
   ```bash
   tar xzf AMC-*-Linux-*.tar.gz
   ./amc
   ```
3. Har maskinen skjerm, åpner admin-siden seg. På en server uten skjerm åpner du adressen som står i loggen fra en annen maskin, for eksempel `http://192.168.1.20:8484`.

Vil du at AMC skal starte av seg selv når maskinen starter, kan du bruke systemd:

```ini
# /etc/systemd/system/amc.service
[Unit]
Description=AuraMusic Companion
After=network-online.target

[Service]
User=DITT-BRUKERNAVN
ExecStart=/home/DITT-BRUKERNAVN/amc
Restart=on-failure

[Install]
WantedBy=multi-user.target
```

```bash
sudo systemctl enable --now amc
```

## Første gang

1. **Lag admin-bruker.** Gjør du det på maskinen AMC kjører på, trenger du ingen kode. Fra en annen maskin trenger du oppsettkoden som står i loggen.
2. **Koble til Torbox eller Real-Debrid**, hvis du vil laste ned musikk.
3. **Velg musikkmappe og lagringsmappe.**
4. **Koble til appene.** Trykk «Legg til enhet» på admin-siden og skriv koden i AuraAmp eller AuraOS.

## Nyttig å vite

- **Starte på nytt:** dobbeltklikker du AMC mens den allerede kjører, åpnes bare admin-siden til den som kjører.
- **Stoppe:** trykk **Stopp AMC** øverst på admin-siden. På Windows kan du også lukke det svarte vinduet. På Linux trykker du Ctrl+C.
- **Innstillinger og logg** ligger her. `amc.log` er det første du bør se i hvis noe ikke virker.

  | System | Mappe |
  |---|---|
  | Windows | `%AppData%\amc\` |
  | Mac | `~/Library/Application Support/amc/` |
  | Linux | `~/.config/amc/` |

- **En annen port:** hvis 8484 er opptatt, start med `-addr :8485`.
- **Ikke åpne nettleseren:** start med `-open never`, eller sett `AMC_NO_BROWSER=1`.
