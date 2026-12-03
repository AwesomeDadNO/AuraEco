# AuraCore: core and modules

Agreed with the owner 2026-12-02. AuraCore is rebuilt from the inside, step by step, not rewritten: after every
step it builds, the tests pass and the apps keep working. New features are written as modules from now on.

## The shape

| Part | What it owns | Optional? |
|---|---|---|
| **Core** | Pairing and devices, profiles, AuraSync, discovery, updates, settings, the admin frame, the **event log and home model** (the ground the local AI will stand on), and the module interface | No |
| **AuraGuard** | Logins and lock-outs, HTTPS and keys, signed links, encryption of everything stored, backups and moving to a new server, later the DNS filter and Time Machine / NAS shares | No (always on) |
| **AuraHome** | Matter, Zigbee (Hue, IKEA Dirigera, Zigbee2MQTT over MQTT), Home Assistant, scenes and cinema mode | Yes |
| **AuraMediaEngine** | Films and TV (library, TMDB, tidying), music (today's AMC part), later photo backup | Yes |

The name AuraGuard is already used for the apps' secure storage (AuraConnect). That fits: AuraGuard becomes the
name for security on both sides.

## The module interface (step 0)

A module gets a small set of things from the core and registers itself. The core never names a module.

- who is asking: logged-in admin, paired device, profile
- its own storage (folder and database tables) and its own settings section
- `emit(event)` into the core's event log, and subscribing to events
- routes under `/api/v1/<module>/…` and a page in the admin frame
- start and stop, so it can be switched off (off = no open routes)

**Event log and home model:** every change becomes an Aura event ("device X in the living room changed",
"film started on the TV", "Anna came home"), whatever produced it: Matter, Home Assistant, Hue or AuraBox.
Kept locally and encrypted by AuraGuard, included in backups. The AI learns from this log, so it never depends on
Home Assistant or any single integration.

## Steps

1. **Module interface, event log and home model in the core.** Small; nothing moves yet.
   *Done 2026-12-02* (`internal/core`, wired in `internal/web/core.go`). The log already collects smart-home
   changes (`home.added/changed/removed`, Nest `home.chime/person/motion`), playback on Aura devices
   (`media.play/pause/stop`), pairing (`link.paired/removed`) and security events (`guard.*`). Admin API:
   `GET/DELETE /api/v1/eventlog`, `GET /api/v1/eventlog/stream`, `GET /api/v1/model`, `GET /api/v1/modules`,
   `PUT /api/v1/modules/{id}`. A year of events is kept; it is part of the database, so backups include it.
   Encryption of the log comes with AuraGuard (step 3).
2. **AuraHome as the first module.**
   *Done 2026-12-02.* What stays is what the home actually uses: Matter, Hue, IKEA Dirigera, MQTT / Zigbee2MQTT,
   Home Assistant, Google Nest (the doorbell), Sonos and Cast (the Nest speakers), scenes, cinema mode and the
   Matter bridge. Samsung TV goes through Home Assistant. Removed, as they were only ever tested: Tuya, Gree,
   Nobø, Adax / Mill, Shelly, Airthings / Netatmo (code, settings, admin cards).
   - AuraHome (`internal/web/homemodule.go`) owns every `/api/v1/home…` route, the MQTT connection and the Nest
     event feed. It is on by default; switched off, its routes answer 404, cinema mode stops and the Home tab
     and its home-screen cards are hidden.
   - Energy (`internal/web/energy.go`) is a module of its own because the prices are Norway only: off on a new
     install, on where it was already set up (price zone, Tibber, Easee or Zaptec), switchable under
     System → Modules.
   - The core gained `AdminOrRemote` access (a paired device with remote rights), a module's own address
     (`/api/v1/<id>`) and modules that start off (`Defaulter`).
3. **AuraGuard.** Part of the core, never switched off (`internal/guard`).
   *First part done 2026-12-02:*
   - One place for lock-outs and security events (moved out of the web server).
   - AuraCore's own key (`guard.key` in the data folder): on Windows protected with DPAPI for the account
     AuraCore runs as, so a copy of the folder elsewhere cannot use it; on Mac and Linux protected by file
     permissions only.
   - Encrypted with it (AES-256-GCM, each value bound to its place): every token, key and password in the
     settings (old plain ones are encrypted on the first start), and the details of every event in the event
     log (kind, time, device and room stay searchable).
   - Backups carry the key inside the password-protected file, so a restored server reads the encrypted log.
   - `GET /api/v1/security` says what is encrypted and how the key is protected, for the new security page.
   *Second part done 2026-12-02:* AuraSync tokens set in config.json are stored as SHA-256 hashes (they are
   only ever compared; plain ones are hashed on the first start); the HTTPS private key (`tls/key.pem`) is
   encrypted with AuraGuard's key, keeping its pin, and room photos are stored encrypted.
   The DNS filter is done (2026-12-03) as a module of its own, `dns` (AuraGuard DNS filter), so it can be
   switched off while AuraGuard itself is always on. Still to do here: Time Machine / SMB shares (needs a
   decision for Windows, see NEXT-BUILD.md). `auth`, `tlscert`, `signurl` and `backup` keep their packages under AuraGuard's rules.
4. **AuraMediaEngine.** `media` and `amc` become one module; music stops being a separate "companion". Remove
   the media controllers that are not needed any more. Photo backup is built here later.
   *Done 2026-12-02* (`internal/web/mediamodule.go`): one switch for films, series and music. Films and TV are
   module routes under `/api/v1/media`; music keeps the addresses the apps use (`/api/library…`,
   `/api/v1/music…`, `/library`) behind the same switch. Off: all of it answers 404 and library scanning stops.
   It starts on wherever films or music were in use. The name AuraMediaManager is gone. Since 2026-12-03 the music
   library is only scanned while the module is on (it stops and starts with the switch). Still to do: removing
   media controllers that are no longer needed (which ones is the owner's call).
5. **Admin page per module.** The core owns the frame (menu, login, security, system); each module brings its own
   page. Done together with the new design, so `app.js` is replaced rather than patched.
6. **Switch modules on and off** from the admin page. *Done 2026-12-02:* System → Modules has a switch per
   module and a way to its own settings (AuraHome → Integrations, AuraMediaEngine → Media library,
   Energy → Power); pages and home-screen cards of a switched-off module are hidden.
   Step 5 came with the new design (2026-12-02): the frame (menu, search, notifications, account) is the
   core's, and each module's pages show only while it is on.

Each step is its own commit and build. Order can change, but 1 comes first: everything else stands on it.

## Linux: on hold, Windows is the server for now

Mac, TV and phone could not reach AuraCore running as a Flatpak on CachyOS. Most likely cause: CachyOS turns on
its firewall (ufw) by default, which blocks incoming connections to 8989/8990 (TCP) and discovery on 47132 (UDP),
and a Flatpak cannot open the firewall itself. To check before choosing a fix:

- with AuraCore running: does `http://<linux-ip>:8989` open in a browser on the Mac?
- is ufw or firewalld active, and does allowing those ports fix it?

Better ways to ship it, depending on the answer: a native package (Arch package / AppImage) whose installer adds
the firewall rule with the user's consent, or a first-run check in AuraCore that says plainly "the firewall
blocks Aura devices" with a one-click fix. The Flatpak stays for AuraBox, where it fits well.
