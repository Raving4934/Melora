<div align="center">

<img src="apps/web/public/favicon.svg" alt="Melora Logo" width="88" height="88" />

# Melora

Self-hosted music streaming service & standalone Android local music player

[![Android](https://img.shields.io/badge/Android-v0.3.3-3567e8?style=flat-square)](https://github.com/Raving4934/Melora/releases/tag/android-v0.3.3)
[![Web / NAS](https://img.shields.io/badge/Web%20%2F%20NAS-v0.1.7-3567e8?style=flat-square)](https://github.com/Raving4934/Melora/releases/tag/v0.1.7)
[![Android](https://img.shields.io/badge/Android-8.0%2B-3DDC84?style=flat-square&logo=android&logoColor=white)](https://github.com/Raving4934/Melora/releases)
[![Platform](https://img.shields.io/badge/Platform-Android%20%7C%20Web%20%7C%20Docker%20%7C%20fnOS-blue?style=flat-square)](packaging/fpk)
[![Architecture](https://img.shields.io/badge/Design-Neutral%20Architecture-059669?style=flat-square)](DISCLAIMER.md)
[![React](https://img.shields.io/badge/React-19-61DAFB?style=flat-square&logo=react&logoColor=black)](apps/web)
[![Go](https://img.shields.io/badge/Go-1.27-00ADD8?style=flat-square&logo=go&logoColor=white)](apps/server)
[![License](https://img.shields.io/badge/License-Non--Commercial-blue?style=flat-square)](LICENSE)

<p align="center">
  <a href="README.zh-CN.md">简体中文说明文档</a>
  ·
  <a href="LICENSE">License</a>
  ·
  <a href="DISCLAIMER.md">Disclaimer & Neutrality</a>
</p>

</div>

---

## 📖 Introduction

**Melora** is a music playback and media management system designed for personal and home use. It consists of two standalone components:

- **Android Client**: A native Android app that functions as an offline-first local music player;
- **Web / NAS Server**: Built with Go and React, suitable for self-hosting on private NAS systems (such as fnOS) or Linux servers.

### Core Design Principles

1. **Zero Copyrighted Media & Built-in Scrapers**: Public source code and release builds do not contain copyrighted audio files, nor do they bundle scraping or cracking mechanisms targeting commercial music services.
2. **Independent Operations**: The Android client is fully standalone and does not require a server instance.
3. **Standard Extension Support**: Provides a restricted JavaScript sandbox allowing users to optionally import third-party source scripts compatible with the LX specification.

---

## 📱 Screenshots & Preview

<p align="center">
  <img src="assets/screenshots/preview-screens.jpg" alt="Android Interface & Features Preview" width="100%" />
</p>

<p align="center">
  <img src="assets/screenshots/preview-player.jpg" alt="Player & Word-by-Word Timed Lyrics Preview" width="100%" />
</p>

---

## 🌟 Key Features

### 📱 Android Client
- **Local playback** — MP3, FLAC, AAC, Vorbis, and Opus continue to use Media3 and Android decoders. Seekable local files also support APE, ALAC, WMA, DSF, and DFF. DSD is converted to PCM. The additional decoders only handle local audio.
- **Local Library Management** — Scan device audio, filter short clips and notifications, and read tags and artwork.
- **Embedded lyrics** — Melora reads and writes LRC and TTML in MP3, FLAC, standard M4A/MP4, single-stream Ogg Vorbis/Opus, APE (APEv2), standard RIFF/WAV, WMA (ASF), and DSF files. Writes to the current song wait until you switch tracks or clear the queue. Fragmented MP4, chained or multiplexed Ogg, RF64, and DFF files are unsupported for writing.
- **CUE playback** — Keep the `.cue` sheet and the audio named by its `FILE` entries in the same folder. Grant folder access and rescan. Each audio track starts at `INDEX 01`, and the last track continues to the end of its file. You can queue and favorite tracks separately. Album lyrics follow each track’s timeline. To protect the shared file, individual tracks cannot delete it or overwrite its lyrics.
- **Playback & UI**: Built with Jetpack Compose, featuring cover/vinyl playback views, scrolling synchronized lyrics, desktop floating lyrics, and native media notifications/lock-screen controls.
- **Native Timed Lyrics** — Full-screen and mini players share one renderer for enhanced LRC and Apple/AMLL-style TTML, with word highlighting, translations, romanization, duets, and background vocals. Lines share the page’s selected alignment, and full-screen word fill uses neutral monochrome text without glow. Manual browsing resumes spring following after about three seconds. Plain LRC uses line timing by default. Simulated word timing is optional in playback settings.
- **Local lyrics** — In automatic mode, Melora looks for same-name TTML, YRC, QRC, KRC, and LRC files in that order, then tries embedded lyrics and online matching. YRC, QRC, and KRC require plain text timing data. Melora skips encrypted files. Android's media library may lack access to text files. Grant access to the music folder in local music settings and rescan after adding or removing sidecars. Manual lyric selections take precedence.
- **Source Scripts & Search**: Supports user-imported extension scripts (compatible with the LX specification) running inside an embedded QuickJS sandbox; provides multi-source concurrent search and streaming result aggregation.

### 🖥️ Web / NAS Server
- **Lightweight Backend**: Developed in Go with low resource usage and built-in anti-SSRF protections for outbound requests.
- **Modern Web Interface**: Built with React 19 and TypeScript, responsive across desktop and mobile browsers.
- **Multiple Deployment Options**: Provides `.fpk` packages for fnOS (飞牛私有云) and standard Docker / Docker Compose setups.
- **Server-Side Sandbox**: Executes imported source extension scripts in isolated worker processes for home network and remote streaming.

---

## 📊 Dual-Platform Comparison

| Dimension | 📱 Android Client | 🖥️ Web / NAS Server |
| :--- | :--- | :--- |
| **Supported OS** | Android 8.0+ (`arm64-v8a` only) | Linux / fnOS / Docker / Private Cloud |
| **Tech Stack** | Kotlin + Jetpack Compose + Media3 | Go + SQLite + React 19 + TypeScript |
| **Runtime Dependency** | **Completely Standalone** (local install, no server required) | **Self-Hosted** (accessed via web browser) |
| **Audio Engine** | Android Media3 native framework | Browser Web Audio / HTML5 Audio |
| **Metadata & Tags** | Reads & parses local audio tags and embedded artwork | Embeds ID3v2 / Vorbis metadata when exporting |
| **Extension Sandbox** | Embedded QuickJS sandbox | Isolated worker subprocess sandbox |

---

## 📌 Audio Sources and Usage Boundaries

1. **Behavior Without Configured Sources**:
   - Without imported source scripts, local playback, playlist browsing, charts, and metadata search remain fully functional.
   - Online streaming and downloads require manually importing and enabling a script under **Settings → Custom sources**.
2. **Neutrality & Copyright Boundaries**:
   - Melora does not provide, maintain, or distribute source resolver scripts for commercial platforms.
   - Remote album covers, lyrics, and user-downloaded files are retrieved based on user-configured scripts or external services, and do not indicate that the release includes commercial media.
3. **Audio Quality Indicators**:
   - Quality badges (such as HR, SQ, HQ, 128K) are based on the script's returned payload and actual stream parameters; an HR badge does not guarantee a true 24-bit audio stream.
4. **Demo Mode**:
   - Demo mode must be explicitly enabled via `MELORA_DEMO_MODE=1`. An empty source list does not silently activate demo mode.
5. **Release Channels & Upgrade Notes**:
   - Android and Web/NAS maintain separate release tags. The current Android baseline is `android-v0.3.3`; the Web/NAS baseline is `v0.1.7`.
   - The Android production signing key is preserved, and `versionCode` is set to `33`. Install the new APK over an existing installation without clearing data or uninstalling.

---

## 🚀 Quick Start

### 📱 Android Client

1. **Download & Install**: Grab `melora-android-v0.3.3-arm64-v8a.apk` from [GitHub Releases](https://github.com/Raving4934/Melora/releases) and install it on your device.
2. **Play Local Music**: Open the app, navigate to "Local Music", grant storage permissions or tap "Scan Media Library" to start playing offline.
3. **Import Source Extensions**: If online capabilities are needed, import a compatible `.js` script in **Settings → Custom sources**.

---

### 🖥️ Web / NAS Deployment

#### Option A: fnOS (飞牛私有云) Package (Recommended)

1. Download the architecture-specific package from [GitHub Releases](https://github.com/Raving4934/Melora/releases):
   - x86-64 devices: `melora-0.1.7-linux-amd64.fpk`
   - ARM64 devices: `melora-0.1.7-linux-arm64.fpk`
2. Open the fnOS desktop, go to **App Center** → **Manual Install**, and upload the `.fpk` file.
3. Open **App Settings → Accessible Files** in fnOS and grant Melora access to a music folder. Read access supports browsing, playback, and downloading copies. Deleting songs from the NAS requires write access. Restart Melora from App Center if a newly authorized folder does not appear yet.
4. In Melora, open **Settings → Local Music**, enable Local Music, and select an authorized folder. You can filter audio under 60 seconds or under 1 MiB independently. Turning Local Music off hides its sidebar entry and keeps the files. An existing folder selection carries over on upgrade if Melora still has access.
5. For server downloads, grant Melora write access to a download folder in fnOS, then select it in Melora under **Settings → Downloads**.

The fnOS edition is limited to administrators who share the existing library and records. On fnOS 1.2.0401 or later, the desktop host and mobile app (1.34.0 or later) let you open **fnOS App Settings** from Melora’s music folder picker. Grant access under **Accessible Files**, then return to the picker and refresh the list. Automatic appearance follows the host theme. Mobile app 1.36.0 or later keeps the fnOS menu above Melora’s own navigation. Older hosts and standalone browsers can still use the steps above.

To open a song from the fnOS file manager, choose a file in the active authorized music folder that passes the library filters. If autoplay is blocked, press Play. The song menu can also open file details in fnOS.

##### Known issues in the fnOS mobile app

The following issues can occur on some devices when opening the FPK edition of Melora inside the fnOS mobile app. No reliable fixes are currently available.

1. **Screen rotation** — Melora may switch between portrait and landscape even when auto-rotate is disabled in the phone’s system settings.
2. **Background playback** — On near-stock Android and some other operating systems, playback may stop after a few dozen seconds in the background and resume automatically when you return to the fnOS app.
3. **Gaps along the player edges in dark mode** — When you open the player in dark mode, a thin strip of missing pixels may leave a visible gap along the edge of the page.

#### Option B: Docker Compose

For Synology, QNAP, TrueNAS, Unraid, or general Linux servers:

```bash
# 1. Copy the environment configuration template
cp deploy/.env.example .env

# 2. Edit .env and set an admin password (recommended 8+ characters)
# MELORA_ADMIN_PASSWORD=your_secure_password

# 3. Pull images and launch in the background
docker compose pull
docker compose up -d
```

The service listens on `127.0.0.1:3780` by default. Setting up an HTTPS reverse proxy (e.g. Nginx, Caddy, NPM) is recommended for production use.

Downloads use the browser by default. To enable server downloads on a supported image version, create a dedicated host directory writable by the container user (UID `10001`). Enable the `/srv/melora-downloads:/downloads` mount and `MELORA_DOWNLOAD_ROOT: /downloads` in `docker-compose.yml`. Run `docker compose up -d` again, then choose **Server downloads** and select the directory in Melora settings.

To provide a library for **Local Music**, enable `MELORA_MUSIC_ROOT: /music` and the separate `/music` bind mount in `docker-compose.yml`. Replace the example `/srv/melora-music` source with an existing host directory that UID `10001` can read. Run `docker compose up -d`, then manage the folder and filters under **Settings → Local Music**. The read-only (`ro`) mount supports browsing, playback, and downloading copies to the browser. To allow deletion of files from the host music folder, use read-write (`rw`) by setting `read_only: false` and grant UID `10001` write access to the containing directories.

### Storage on the web and fnOS

Browsers connected to the same Melora server share favorites, playlists, the queue, and the latest position in each audiobook without WebDAV. After upgrading, open Melora online in your original browser or fnOS app before clearing site data so it can upload existing favorite artists, albums, and audiobook positions.

Each browser keeps its own themes, cover style, quality badges, lyric size and layout, autoplay on startup, volume, and audio transport. The library shares the startup page and feature switches such as word timing and simulated word timing.

Sources imported from public URLs can be checked for updates in other browsers on the same server. For older imports, use **Check for updates** in the original browser. The server saves the URL once it verifies that the script matches or you approve an update. URLs with query parameters stay in the current page only.

### Import and update online playlists

In **My Library → Import online playlist**, paste a public playlist link or share text from Kuwo, Kugou, NetEase Cloud Music, QQ Music or Migu. You can also import from an online playlist’s detail page. Review the tracks before saving. If you already imported the same source, choose to update an existing playlist or save a copy. Each playlist holds up to 10,000 tracks. Importing saves metadata only.

Choose **Update from original playlist** to review changes. Updates keep songs you added and skip songs you removed. If the service returns only part of a playlist, Melora shows a warning and preserves existing tracks and their order. **Settings → Sync and Backup → Automatically update online playlists** is off by default. When enabled, the server checks about every 24 hours, even with the browser closed.

### Sync records with Android over WebDAV

In **Settings → Sync and Backup → WebDAV Sync**, enter the same WebDAV root URL, account, and subfolder as on Android. The default subfolder is `Melora`. Save the connection and turn on **Sync my records**. Melora adds `records/` to the subfolder automatically.

For fnOS and network deployments, use a public HTTPS WebDAV endpoint reachable from the server. Private IP addresses are supported only when the standalone server listens on loopback and you connect locally. The connection test checks read access to the root. Sync also needs permission to create and write to `records/` in the selected subfolder.

While the server is running, it syncs favorites, playlists, recent plays, and audiobook positions even with the browser closed. It checks at startup, when enabled, about every two minutes while idle, and about 15 seconds after local changes. **Sync now** also works with background sync off. Deleting a whole playlist on the web leaves the Android playlist intact. Audio files stay on their devices. For previously synced playlists imported from the same source, track membership and order sync in both directions. Concurrent edits preserve each side’s version.

If you previously removed a favorite track or playlist only in the browser, the first merge may restore it from WebDAV.

---

## 🛡️ Security Sandbox & Boundaries

To mitigate security risks when running third-party scripts, Melora provides restricted execution environments:

- **Host Permission Isolation**: Scripts cannot directly access the host filesystem, environment variables, system shell, or raw network sockets.
- **Restricted Network Access**: Requests must pass through the host's HTTP bridge. The Web/NAS server checks destination hosts and redirects to block illicit local network scanning (SSRF protection).
- **Execution Boundaries**: Web/NAS scripts run inside bounded worker processes; the Android HTTP bridge enforces timeouts and response size limits. Only import scripts from trusted sources.

---

## 📁 Repository Structure

```
.
├── android/                 # Android client source (Kotlin + Jetpack Compose)
│   ├── app/                 # Main application module (UI, playback, Media3)
│   └── quickjs-android/     # QuickJS native C++ binding module
├── apps/
│   ├── server/              # Server backend source (Go)
│   └── web/                 # Web frontend source (React 19 + TypeScript + Vite)
├── packaging/
│   └── fpk/                 # fnOS package configuration and assets
├── deploy/                  # Docker and Docker Compose deployment configs
└── docs/                    # Architecture and specification documentation
```

---

## 🛠️ Building from Source

### Web & Server

Build toolchains: Node.js 26.15.1 and Go 1.27.5. The Go module keeps a minimum of Go 1.26 and declares the preferred toolchain in `go.mod`.

```bash
# Build frontend
npm ci
npm run build

# Build Go server (in apps/server)
cd apps/server
go build -o melora-server ./cmd/melora
```

### Android Client

- On x86-64 Linux, use JDK 17 and the Android SDK and NDK specified in `android/app/build.gradle.kts`. Use Rust 1.88 or later for audio processing. Run `rustup target add aarch64-linux-android` and add `x86_64-linux-android` for x86_64 debug builds. Building the audio libraries requires Bash, curl, GNU Make, XZ, GNU coreutils, and flock. The first build downloads and verifies the FFmpeg source. See the [audio build guide](android/tools/audio/README.md) for offline setup and rebuild instructions.
- Build Debug APK:
  ```bash
  cd android
  ./gradlew :app:assembleDebug
  ```
  > **Note**: Debug and Release builds use separate package names for side-by-side testing. Release signing credentials are provided via environment variables (`MELORA_KEYSTORE_PATH`, `MELORA_KEYSTORE_PASSWORD`, `MELORA_KEY_ALIAS`, `MELORA_KEY_PASSWORD`). Never hardcode or commit keystores and secrets to the repository.

---

## 💖 Acknowledgements

- [lyswhut/lx-music-desktop](https://github.com/lyswhut/lx-music-desktop): Parts of the catalog metadata structures and source extension protocol compatibility are derived from LX Music (licensed under Apache-2.0). Thanks to the original author and open-source community for their exploration and contributions.
- <a href="https://linux.do" target="_blank"><img src="https://cdn3.ldstatic.com/original/4X/d/1/4/d146c68151340881c884d95e0da4acdf369258c6.png" alt="LINUX.DO" height="24" /></a>: A friendly technical community.

---

## ⚖️ Technical Neutrality & Disclaimer

1. **Personal & Educational Use**: Melora is developed as an open-source technical exploration into modern media streaming architectures and personal library management.
2. **Zero Copyrighted Assets**: Public source repositories and precompiled release packages do not host, bundle, or distribute any copyrighted music, lyrics, or proprietary assets.
3. **Non-Commercial Restrictions**: The codebase is licensed under a dedicated non-commercial license ([LICENSE](LICENSE)). Commercial exploitation, paid repackaging, and bundling unauthorized commercial scrapers are strictly prohibited.
4. **Copyright Protection**: If any rights holder believes content in this repository infringes upon their rights, please review our disclaimer and reach out for prompt handling.
5. For complete legal terms and operational boundaries, please review **[DISCLAIMER.md](DISCLAIMER.md)**.

---

<div align="center">
  <sub>Made with passion for music lovers.</sub>
</div>
