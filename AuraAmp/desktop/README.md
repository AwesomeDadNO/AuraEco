# AuraAmp Desktop

Cross-platform desktop build of **AuraAmp** (Windows / macOS / Linux), ported from the
AuraAmp Android app (`AURA_AMP_v1.3.0_Android`). Design follows the AuraAmp reference screens
(dark teal, mint pills, orange transport).

## Stack

- **Electron 31** + **React 18** + **TypeScript**, built with **electron-vite**, packaged with **electron-builder**.
- All network/data runs in the **main process** (mirrors Android's IO layer and avoids browser CORS on the Deezer API).
- Audio plays in the **renderer** via a single `HTMLAudioElement`.

```
src/
  shared/types.ts        shared data models (ported from Models.kt)
  main/
    index.ts             Electron entry + all IPC handlers
    services/
      http.ts            fetch helper (ported from httpGet)
      deezer.ts          Deezer client (DeezerApi.kt)
      itunes.ts          iTunes RSS charts (MusicRepository.kt)
      eclipse.ts         full-stream resolver via Deezer ARL (EclipseManager.kt)
      musicRepository.ts home content aggregator (MusicRepository.kt)
      servers.ts         Jellyfin / Emby / Plex connectors
      lyrics.ts          synced lyrics (lrclib.net; ~ AuraLyricsClient)
      store.ts           persistent library + settings (UserPreferences + managers)
      downloads.ts       offline downloads (DownloadManager/Service)
  preload/index.ts       typed window.aura bridge
  renderer/src/
    store.ts             app + player state (zustand) and the audio engine
    App.tsx              layout shell + routing
    components/          Sidebar, TopBar, RightRail, PlayerBar, TrackRow, Icons, menus
    views/               Home, Artist, Album, Playlist, Search, Library, Stats, Settings
```

## Features ported from Android

- **Discovery**: Deezer global/region charts, artist radio recommendations, iTunes Top Songs/Albums (mapped to Deezer for full playback), curated "Playlist for you" rails.
- **Browse**: artist pages (info, top tracks, releases, similar artists), album pages, search (songs / artists / albums).
- **Playback**: queue, play-next, add-to-queue, shuffle, repeat (off/all/one), seek, volume, prev/next, waveform, now-playing card.
- **Full-quality streaming**: paste your Deezer **ARL token** in Settings → Eclipse resolver returns a full MP3 URL. Without it, 30-second previews play.
- **Library**: Liked songs, user playlists (create/rename/delete/add/remove), Downloads, Recently played, Followed artists, Listening stats.
- **Media servers**: connect **Jellyfin / Emby / Plex** and stream your own library.
- **Lyrics**: synced + plain via lrclib.net.

> Settings → paste ARL for full tracks, set your region, connect a media server.

## Develop

```bash
npm install
npm run dev        # hot-reload dev build
```

## Build & package

```bash
npm run build      # compile main/preload/renderer -> out/
npm run dist:mac   # .dmg + .zip   (release/)
npm run dist:win   # NSIS installer + portable
npm run dist:linux # AppImage + .deb
npm run pack:dir   # unpacked app only (fast, no installer)
```

The unpacked macOS app is at `release/mac-arm64/AuraAmp.app`. Because it is unsigned, the first
launch needs **right-click → Open** (Gatekeeper). Provide an Apple Developer certificate to
`electron-builder` to sign/notarize for distribution.

## Notes / not yet ported

- **AuraConnect** cast/remote-to-TV (LAN pairing protocol from `coretex.kt`) is not wired yet — it needs the receiver side and is a separate module.
- **Spotify import** and **Chromecast** are Android-platform integrations; desktop equivalents are stubs/future work.
- App icons use the Electron default until branded icons are added under `build/`.
