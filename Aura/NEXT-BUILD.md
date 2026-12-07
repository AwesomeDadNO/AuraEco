# Notes for the next build

Written down 2026-12-02 from the owner's list. Items marked *Done* were built 2026-12-03.

## Install and connect

- **Windows .exe installer.** Setup wizard, AuraCore as a Windows service (no console window, starts with the
  PC), Start menu shortcut that opens the admin page, firewall rules set by the installer, data in
  `C:\ProgramData\AuraCore` (moving what is in `%AppData%\auracore`), updates keep the data, clean uninstall.
  Built with NSIS on the Mac (needs Homebrew `makensis`). Network shares must be given as `\\nas\share`
  (a service does not see mapped drives) — the folder picker should say so.
- **Tailscale: make it clearer that the OAuth client is only needed for HTTPS** (and for giving devices their
  own keys); plain remote access works without it.
  *Done 2026-12-03:* the Tailscale card says the auth key and the Tailscale app are all remote access needs, that
  HTTPS needs MagicDNS and HTTPS certificates turned on in the Tailscale console (no OAuth client), and the OAuth
  client sits under "Optional: built-in Tailscale for Aura devices" (only for AuraBox/AuraAmp without the app).
- **Other ways in than Tailscale?** Candidates: Cloudflare Tunnel (no app on the phone, works in any browser,
  but traffic passes Cloudflare), WireGuard built in (like Tailscale, without the account), or plain port
  forwarding with HTTPS (simplest, most exposed). Decide what fits "for everyone".

## Files, backup and photos

- **Upload to the music and video folders** from the admin page (and apps): a file browser for moving
  music and video files in, so nobody has to use Finder/Explorer or the NAS's own tools.
  *Done for the admin page 2026-12-03:* Media → "Add files": pick the music folder or a film/TV folder and a
  subfolder, drop files in, see progress. Only music, video, subtitle and cover files, never outside the folder,
  never overwriting unless "Replace" is on; the library rescans after. Not done: upload from the apps, and a
  file browser to move or rename what is already there.
- **Backup towards a NAS-like solution**, photos first.
- **Photo handling per user and device, encrypted, without a separate login.** Identity from the paired
  device (and Tailscale's identity, or a Cloudflare tunnel for access from outside). Pick what protects best
  and is easiest to connect.
- **Sorting photos:** tell screenshots, scans, important photos and ordinary photos apart (a screenshot of a
  conversation matters; a screenshot of a picture on the web does not), and find duplicates.
  *Done in AuraCore 2026-12-03 (`internal/web/photosort.go`):* every photo is sorted when it arrives (older ones in
  the background) into photo, screenshot (with text, or of a picture), document (photographed or scanned paper)
  or video, with "worth keeping" on documents and screenshots with text, from the picture itself, its name
  (English, Norwegian and the other app languages) and its EXIF camera tags. Nearly the same pictures (bursts,
  re-saved copies) are found with a picture fingerprint and grouped, the largest suggested to keep.
  `GET /api/v1/photos?kind=…&keep=1`, `GET /api/v1/photos/sorted`, AuraConnect `photos.sorted`. Not done: the
  apps showing it (AuraAmp/AuraBox photo views), letting people correct a photo's kind, and AI-level
  understanding (what is in a picture); the rules are simple and can be wrong.

## Smart home

- **Scenes must get better — "if this on AuraBox, then that in the living room".** The point: when a film
  starts on AuraBox on the TV, something happens with the lights. Today a scene cannot be tied to an event.
  Needs triggers (film starts/pauses/stops on a chosen device, time of day, sunset, a sensor, a door) with
  conditions (room, who is watching) and actions (a scene, single devices) — automations, not only scenes.
  Cinema mode today covers only part of this.
  *Done 2026-12-03 (`internal/automate`, Home → Automations):* triggers are a film starting, pausing or stopping
  on an Aura device (or any), a device turning on or off or changing state, a reading going above or below a
  value, a time of day, and Nest doorbell, person, motion and sound. Limits: a time window (may pass midnight),
  weekdays, and another device being on or off. Steps: any device or scene, each with a delay of up to an hour.
  Automations never unlock a lock, cannot loop faster than every 5 seconds, and every run is in the event log.
  Not done: sunrise/sunset (AuraCore has no location yet), "who is watching" (playback does not carry the
  profile yet), and device triggers wait for the next home poll (up to a minute) for integrations that do not
  push changes.
- **Integrations to add:** Yale (locks), Xiaomi / Mi Home (and Aqara), D-Link and similar 2.4 GHz Wi-Fi devices,
  Bluetooth devices.
- **More integrations a better smart home platform needs?** To look at: Zigbee directly (a USB stick, without
  Home Assistant), Z-Wave directly, Sonoff/eWeLink, TP-Link Kasa/Tapo, Somfy (blinds), Verisure/Ajax (alarm),
  Ring/Arlo/Eufy (cameras), Daikin/Mitsubishi/Panasonic (heat pumps), Ecovacs/Roborock (vacuums),
  LG/Samsung TVs, Elko/Futurehome/Heatit (Norway), Nexa (433 MHz), weather stations.
- **A dedicated AuraHome app**, both for control and for making it simple to add new devices.

## AuraSecurity

- **Protection for everyone on the home network:** block viruses/malware, phishing, hacking attempts and ads.
  The practical core is a DNS filter built into AuraCore (like Pi-hole / AdGuard Home): AuraCore answers
  DNS for the network and refuses known malware, phishing, tracker and ad domains from maintained block lists,
  with per-device and per-profile rules (stricter for kids). For it to cover everyone, the router must hand out
  AuraCore as DNS — needs a simple guide per router, or AuraCore as DHCP server as an option. Add: alerts for
  new/unknown devices on the network, a list of what each device talks to, blocked-today counts.
  *Done 2026-12-03 (`internal/dnsfilter`, AuraGuard → DNS filter, module `dns`, off until switched on):*
  AuraCore answers DNS (UDP and TCP, port 53) for the home network only (never an open resolver) and blocks
  with maintained lists, downloaded daily: ads and trackers (StevenBlack), malware (URLhaus), phishing
  (Phishing Army) for everyone; adult and gambling (StevenBlack) only for devices set to strict, which also get
  safe search in Google, Bing, DuckDuckGo and YouTube. Per-device setting (normal, strict, off) by IP address,
  own block and allow lists, extra lists by URL, trackers hiding behind a CNAME are caught. Everything let through
  goes on encrypted (DNS over HTTPS to Cloudflare and Quad9 by default, reached without DNS so there is no loop),
  answers are cached. The page shows lookups and blocks today per hour, the most blocked, every device that has
  asked, and the latest lookups with Allow/Block buttons (the list can be turned off for privacy). A new device
  on the network writes `guard.new_device` to the event log; the security page shows whether the filter runs.
  Not done: AuraCore as DHCP server, a per-router guide, profiles (the setting is per IP address, so devices
  need a fixed address in the router), blocking DNS over HTTPS that devices do on their own (browsers and phones
  that use their own encrypted DNS go around any filter like this), and an alert when a new device turns up
  (it is in the event log, not yet a notification). On Linux, port 53 needs CAP_NET_BIND_SERVICE.
- **All communication encrypted and protected.** Started 2026-12-02: AuraCore serves HTTPS on the home network
  (HTTP port + 1, its own key, pinned by AuraBox and AuraAmp at pairing; old pairings move over by themselves) and
  can refuse unencrypted device calls. Still open: the iPad (needs the Darwin engine's pin check), desktop VLC film
  links (plain, signed links), AuraAmp music/cover links (plain for Chromecast), and AuraConnect/AuraPlay traffic.
- **A server that is hard to hack.** No promise of "unhackable", but: admin login with two-factor (*done
  2026-12-03*: AuraGuard → Two-factor login, an authenticator app plus 8 one-time recovery codes; the secret is
  encrypted with AuraGuard's key and never shown in the settings, wrong codes lock out like wrong passwords, and
  this machine still gets in without logging in; a QR code to scan, drawn in the page so the secret goes nowhere else), rate limits and
  lock-out on failed logins, nothing exposed to the internet unless chosen, automatic updates, signed releases,
  least-privilege service account, a security check page ("what is open, what is exposed"), and an external
  security review of AuraCore before it is offered to others.

## NAS and Time Machine

- **Media and music folders as NAS disks:** the folders AuraCore already manages (music, films/series, backups)
  shared on the network so computers can open them like a drive, without NAS software clutter. Simplest route:
  let AuraCore set up the operating system's own file sharing (SMB) for those folders with one switch each.
- **Mac Time Machine, switched on and off in "NAS":** one switch that makes a Time Machine destination Macs find
  on their own, with a size limit. Note: Time Machine over the network needs an SMB server with Apple's Time
  Machine extensions (Samba "fruit"). That is easy on Linux and macOS, but **Windows' own file sharing is not a
  supported Time Machine destination** — on the Windows server it needs Samba (e.g. in WSL) or a different plan.
  Decide before building.

## Design

- **Design, design, design.** The admin page still looks poor; the owner is working out a better direction.

## Still open from this round

- Films do not play on the TV ("No source could be played"): the TV build that shows the player's error code
  is built; waiting for the code in brackets. AuraCore 1.0.32+ logs film starts and refused links.
- Not committed yet: AuraSync on Windows fix (file:/// address), scripts/build-windows.sh, the playback
  diagnostics (Media3 error code, AuraCore film log).
