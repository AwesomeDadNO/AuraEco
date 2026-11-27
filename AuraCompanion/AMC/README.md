# AuraMusic Companion (AMC)

**AuraMusic Companion (AMC)** is a single-binary music library server, search engine, and download manager designed for the **Aura** ecosystem (such as **AuraAmp** for mobile and **AuraOS** for TV).

It serves a web-based Admin Dashboard for configuration, manages your local music library, streams audio with HTTP Range support, and coordinates music downloads across multiple sources—all while running as a lightweight background service.

---

## Features & What AMC Does

- **Zero Installation & Portable:** AMC runs as a single executable file on macOS, Windows, and Linux. No database or external runtime setup required.
- **Local Music Scanner:** Scans your music directory for changes every minute and performs deep tag re-indexing to extract artists, albums, tracks, and cover art.
- **Aura App Pairing & Discovery:** Built-in UDP discovery (port `47132`) and 6-digit pin code pairing (AuraConnect protocol) for mobile phones, tablets, and TV devices.
- **Real-Time Live Events (SSE):** Pushes real-time library updates and download progress to connected apps via Server-Sent Events (`/api/events`).
- **Unified Automatic Search & Ranking:** Automatically queries enabled sources concurrently and ranks hits by format quality:
  1. **Hi-Res / Lossless FLAC & WAV**
  2. **High-Quality MP3 (320kbps / V0)**
  3. **YouTube Direct Audio**
- **Metadata Enrichment:** Free lookups via **MusicBrainz** and **Cover Art Archive** for album details and high-resolution covers.

---

## Out-of-the-Box (Zero-Config Mode)

AMC works out of the box with zero external configuration or credentials required:

1. **Local Music Streaming:** Point AMC to your music folder (`music_dir`), and it immediately indexes and streams your existing music library.
2. **Built-in Torrent Indexer (Knaben):** Pre-configured public tracker search.
3. **Built-in Native Soulseek Client:** Direct P2P search and retrieval from the Soulseek network for FLAC, WAV, and MP3 tracks.
4. **Built-in Native YouTube Client:** Direct audio extraction for un-protected YouTube videos.

---

## Optional Add-Ons & Enhancements

While AMC works standalone, you can optionally connect external services and tools to unlock 100% download reliability, cloud torrent caching, and access to protected VEVO tracks.

### 1. Debrid Cloud Downloading (Torbox, Real-Debrid, AllDebrid)
- **Why use it:** Downloads torrents at high speed into your cloud storage and copies the audio files directly to AMC's download folder without requiring local BitTorrent clients or active seeders.
- **How to enable:**
  1. Open the AMC Admin Dashboard (`http://localhost:8484`).
  2. Go to **Debrid-tjenester** (Debrid Services).
  3. Click **Koble til** (Connect) next to Torbox, Real-Debrid, or AllDebrid.
  4. Complete the 4-character PIN authorization on the provider's website.

---

### 2. Soulseek Daemon (Slskd)
- **Why use it:** Slskd is a modern headless Soulseek daemon. Connecting Slskd to AMC grants access to the full Soulseek P2P music library with user queues and album folder downloads.
- **How to enable:**
  1. Run Slskd on your server or local network (e.g., via Docker: `slskd/slskd` on port `5030`).
  2. In the AMC Admin Dashboard, go to **Søkekilder** (Search Sources).
  3. Enter your Slskd address (e.g., `http://localhost:5030`) and your Slskd API Key.
  4. Click **Test Soulseek** and press **Lagre innstillinger** (Save).

---

### 3. `yt-dlp` CLI (For Protected & VEVO YouTube Tracks)
- **Why use it:** YouTube protects official VEVO and copyright-managed music tracks with JavaScript signature ciphers (`n`-sig throttling). Installing the `yt-dlp` command-line utility on the host machine enables 100% decryption of any YouTube track.
- **How to install:**
  - **macOS:**
    ```bash
    brew install yt-dlp
    ```
  - **Windows:**
    Download `yt-dlp.exe` from [yt-dlp Releases](https://github.com/yt-dlp/yt-dlp/releases) and place it in your system PATH or AMC directory.
  - **Linux:**
    ```bash
    sudo wget https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp -O /usr/local/bin/yt-dlp
    sudo chmod a+rx /usr/local/bin/yt-dlp
    ```
- AMC automatically detects `yt-dlp` in your system `PATH` and uses it for YouTube downloads.

---

### 4. Cobalt API
- **Why use it:** An alternative API service for downloading audio from YouTube and web video platforms.
- **How to enable:**
  1. In the AMC Admin Dashboard under **Søkekilder**, enter your custom Cobalt API endpoint (e.g., `https://api.cobalt.tools`).
  2. Click **Test YouTube** and press **Lagre innstillinger** (Save).

---

### 5. Prowlarr / Jackett Indexers
- **Why use it:** Aggregate private or custom Torrent and Usenet indexers for music discographies.
- **How to enable:**
  1. Open Prowlarr (`http://localhost:9696`).
  2. Copy the API Key from **Settings → General → API Key**.
  3. In AMC Admin Dashboard, check **Prowlarr**, paste the URL and API Key, and click **Test Prowlarr**.

---

## Quick Start Guide

### macOS
1. Unzip `AMC-<version>-macOS.zip` and move `AMC.app` to `/Applications`.
2. First time: Right-click `AMC.app` → **Open** → **Open**.
3. The Admin page automatically opens in your browser at `http://localhost:8484`.

### Windows
1. Double-click `AMC-<version>-Windows-x64.exe` (or `ARM64.exe`).
2. If prompted by Windows Defender, click **More info** → **Run anyway**.
3. Allow private network access in the Windows Firewall prompt so Aura apps can discover AMC.

### Linux & Raspberry Pi
1. Extract and run:
   ```bash
   tar xzf AMC-*-Linux-*.tar.gz
   ./amc
   ```
2. Open `http://localhost:8484` (or `http://<server-ip>:8484` on headless servers).

---

## Command-Line Options

```text
amc [flags]

Flags:
  -addr string
        Address to listen on (default ":8484")
  -config string
        Path to config file (default OS user config directory)
  -discovery-port int
        UDP port for AuraCortex discovery (default 47132, 0 to disable)
  -open string
        Open admin page in browser: auto, always, or never (default "auto")
  -version
        Print build version and exit
```

---

## Project Structure & Developer Docs

```text
├── cmd/amc/              # Main entry point and browser auto-launcher
├── internal/
│   ├── config/           # Config persistence (~/.config/amc/config.json)
│   ├── debrid/           # Torbox, Real-Debrid, and AllDebrid PIN authorization
│   ├── downloads/        # Background queue, state machine, and file copier
│   ├── indexer/          # Knaben, Prowlarr, Slskd, YouTube (yt-dlp), and ranker
│   ├── library/          # Audio scanner, tag reader, and indexer
│   ├── link/             # AuraConnect UDP discovery and 6-digit device pairing
│   ├── metadata/         # MusicBrainz API and Cover Art Archive client
│   └── web/              # Admin HTML/JS GUI and REST/SSE API handlers
├── docs/                 # API Specification Documentation
│   ├── app-integration.md
│   ├── download-api.md
│   ├── install.md
│   ├── library-api.md
│   └── pairing.md
└── scripts/release.sh   # Multi-platform release builder
```

Detailed API specs are available in the [`docs/`](docs/) directory:
- [pairing.md](docs/pairing.md) – Discovery and device pairing protocol.
- [library-api.md](docs/library-api.md) – Library listing, search, and streaming endpoints.
- [download-api.md](docs/download-api.md) – Download queue request format.
- [app-integration.md](docs/app-integration.md) – End-to-end integration flow for Aura apps.

---

## License

Part of the **Aura System** ecosystem.
