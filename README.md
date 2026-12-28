<div align="center">

<img src="apps/web/public/favicon.svg" alt="Melora Logo" width="88" height="88" />

# Melora

Play local music and listen to audiobooks on Android, or stream your home library from a NAS to a browser.

[![Android](https://img.shields.io/badge/Android-v0.3.3-3567e8?style=flat-square)](https://github.com/Raving4934/Melora/releases/tag/android-v0.3.3)
[![Web / NAS](https://img.shields.io/badge/Web%20%2F%20NAS-v0.1.7-3567e8?style=flat-square)](https://github.com/Raving4934/Melora/releases/tag/v0.1.7)
[![License](https://img.shields.io/badge/License-Non--Commercial-blue?style=flat-square)](LICENSE)

[简体中文](README.zh-CN.md) · [Android](#android) · [Hi-Fi](#hi-fi-and-audio-output) · [fnOS](#fnos) · [Docker](#docker-compose) · [WebDAV](#sync-records-with-android-over-webdav) · [Build](#building-from-source) · [Changelog](CHANGELOG.md)

</div>

## Choose a release

| What you want to do | Download and install | Requirements |
| --- | --- | --- |
| Play files on a phone or tablet | [Android 0.3.3](https://github.com/Raving4934/Melora/releases/tag/android-v0.3.3) | Android 8.0 or later, ARM64 |
| Install from the fnOS App Center | [Web / NAS 0.1.7 · FPK](https://github.com/Raving4934/Melora/releases/tag/v0.1.7) | fnOS on x86-64 or ARM64 |
| Host a web player | [Web / NAS 0.1.7 · Docker](#docker-compose) | Linux host with Docker Compose |

Android and Web / NAS have independent releases. **Offline playback on Android requires no server or source scripts.** If you use both editions, WebDAV can sync favorites, playlists, recent plays, and audiobook positions. Audio files stay on their devices.

## Screenshots

Android navigation and player views. Available features vary by release.

<p align="center">
  <img src="assets/screenshots/preview-screens.jpg" alt="Search, charts, discovery, playlists, audiobooks, local songs, library, and settings" width="100%" />
</p>

<p align="center">
  <img src="assets/screenshots/preview-player.jpg" alt="Player views and synchronized lyrics" width="100%" />
</p>

## Android

1. Install `melora-android-v0.3.3-arm64-v8a.apk`. You can upgrade in place from an older release signed with the same key.
2. Open **Settings → Local Songs**, tap **Start scan**, and grant access when prompted. You can also grant access to a specific music folder. Once the scan finishes, open **Local Songs** to play your files.
3. To stream or download online songs, import and enable a trusted LX-compatible `.js` script under **Settings → Custom Sources**.

### Library and playback

- **Local library** — Filter short clips during scans, read artwork, and split albums into CUE tracks. Choose **Edit song info** from a song’s menu to change tags, artwork, or lyrics. Automatic metadata completion is off by default. When enabled, it updates the library first. Writing to files requires separate permission.
- **Search and favorites** — Search multiple platforms at once and see results as they arrive. Save tracks, albums, artists, or audiobooks to favorites and import online playlists.
- **Song sharing** — Use the system share sheet to send a local audio file or a link to the original platform for supported online tracks.
- **Music and audiobooks** — Enter immersive mode, use floating lyrics or lock-screen controls, and resume audiobooks where you left off. Bottom navigation is optional in portrait. Landscape and wide screens use the sidebar.
- **Cover styles** — Long-press the artwork to choose a square, circular, or vinyl cover. Fluid Glow and Liquid Planet react to the music.
- **Timed lyrics** — Full-screen and mini lyrics support enhanced LRC and Apple/AMLL-style TTML with word highlighting, translations, romanization, duets, and background vocals. Regular LRC highlights whole lines by default. Playback settings offer simulated word timing.
- **Screen protection** — Keep Screen Awake applies only to the full-screen player. By default, it dims the display and hides the status bar after three idle minutes. Tap to restore the screen. E-ink mode skips dimming.

<details>
<summary>Audio formats, CUE tracks, and lyrics storage</summary>

Melora plays MP3, AAC, FLAC, Vorbis, Opus, and more. Seekable local files also support APE, ALAC, WMA, DSF, and DFF. Melora converts DSD to PCM by default.

- **CUE playback** — Keep the `.cue` sheet and the audio named by its `FILE` entries in the same folder. Grant folder access and rescan. Each audio track starts at `INDEX 01`, and the last track continues to the end of its file. You can queue and favorite tracks separately. Album lyrics follow each track’s timeline. To protect the shared file, individual tracks cannot delete it or overwrite its lyrics.
- **Local lyrics** — In automatic mode, Melora looks for same-name TTML, YRC, QRC, KRC, and LRC files in that order, then tries embedded lyrics and online matching. YRC, QRC, and KRC require plain text timing data. Melora skips encrypted files. Android's media library may lack access to text files. Grant access to the music folder in local music settings and rescan after adding or removing sidecars. Manual lyric selections take precedence.
- **Embedded lyrics** — Melora reads and writes LRC and TTML in MP3, FLAC, standard M4A/MP4, single-stream Ogg Vorbis/Opus, APE (APEv2), standard RIFF/WAV, WMA (ASF), and DSF files. Writes to the current song wait until you switch tracks or clear the queue. Fragmented MP4, chained or multiplexed Ogg, RF64, and DFF files are unsupported for writing.

</details>

### Resuming, seeking, and caching

- **Playback recovery** — After a network interruption or expired stream URL, the player tries to resume at the previous position. It can try another source when automatic switching is enabled.
- **Seeking in long recordings** — On Android 8.1 or later, Melora can reuse seek indexes for local MP3 files at least 30 minutes long when it can verify that the file is unchanged. The first large jump may still require a scan.
- **Disk caching** — Audio, artwork, lyrics, and page data share one cache budget. Audio can use space left over by the other categories.

### Hi-Fi and audio output

Open **Info → Playback quality** in the full-screen player to see the audio signal chain. It lists the source format, processing, the format sent to Android or USB, and the playback device.

Badges such as HR and SQ indicate the source quality tier. The format reaching your headphones also depends on the output route. Bluetooth may re-encode audio, for example. The signal chain shows the codec when Android reports it.

| Goal | How it works |
| --- | --- |
| Adjust the sound | Open **Sound tuning** to choose a preset, adjust the ten-band equalizer, or enable Concert hall. |
| Use a USB DAC through Android | On supported devices running Android 14 or later, Melora can request a preferred USB format. Android may still mix the audio after accepting the request. Check the signal chain for **USB bit-perfect mode**. |
| Use exclusive USB output | Authorize a compatible DAC in the signal chain. Exclusive output bypasses the system mixer. Effects, playback speed, and software volume can still change the samples. |
| Play Native DSD or DoP | Use exclusive USB with a compatible stereo track and DAC. For each connection, confirm only the formats your DAC explicitly supports. Playback falls back to PCM with speed changes, effects, or software attenuation. |

## Web / NAS

The server manages your library and the browser plays audio through HTML5 Audio. Choose either fnOS or Docker. Web demo mode requires `MELORA_DEMO_MODE=1`. It stays off when no sources are configured unless explicitly enabled.

### fnOS

1. Choose the package for your processor from [Web / NAS 0.1.7](https://github.com/Raving4934/Melora/releases/tag/v0.1.7).
   - x86-64 — `melora-0.1.7-linux-amd64.fpk`
   - ARM64 — `melora-0.1.7-linux-arm64.fpk`
2. Open the fnOS desktop, go to **App Center** → **Manual Install**, and upload the `.fpk` file.
3. Open **App Settings → Accessible Files** in fnOS and grant Melora access to a music folder. Read access supports browsing, playback, and downloading copies. Deleting songs from the NAS requires write access. Restart Melora from App Center if a newly authorized folder does not appear yet.
4. In Melora, open **Settings → Local Music**, enable Local Music, and select an authorized folder. You can filter audio under 60 seconds or under 1 MiB independently. Turning Local Music off hides its sidebar entry and keeps the files. An existing folder selection carries over on upgrade if Melora still has access.
5. For server downloads, grant Melora write access to a download folder in fnOS, then select it in Melora under **Settings → Downloads**.

The fnOS edition is limited to administrators who share the existing library and records. On fnOS 1.2.0401 or later, the desktop host and mobile app (1.34.0 or later) let you open **fnOS App Settings** from Melora’s music folder picker. Grant access under **Accessible Files**, then return to the picker and refresh the list. Automatic appearance follows the host theme. Mobile app 1.36.0 or later keeps the fnOS menu above Melora’s own navigation. Older hosts and standalone browsers can still use the steps above.

To open a song from the fnOS file manager, choose a file in the active authorized music folder that passes the library filters. If autoplay is blocked, press Play. The song menu can also open file details in fnOS.

<details>
<summary>Known issues in the fnOS mobile app</summary>

The following issues can occur on some devices when opening the FPK edition of Melora inside the fnOS mobile app. No reliable fixes are currently available.

1. **Screen rotation** — Melora may switch between portrait and landscape even when auto-rotate is disabled in the phone’s system settings.
2. **Background playback** — On near-stock Android and some other operating systems, playback may stop after a few dozen seconds in the background and resume automatically when you return to the fnOS app.
3. **Gaps along the player edges in dark mode** — When you open the player in dark mode, a thin strip of missing pixels may leave a visible gap along the edge of the page.

</details>

### Docker Compose

Download `docker-compose.yml` and `melora.env.example` from [Web / NAS 0.1.7](https://github.com/Raving4934/Melora/releases/tag/v0.1.7) into the same directory. Copy the latter to `.env`. From a source checkout, use `cp deploy/.env.example .env` at the repository root instead. When upgrading, keep your existing `.env` and check that `MELORA_IMAGE_TAG` is set to `0.1.7`.

Set `MELORA_ADMIN_PASSWORD` in `.env` to at least eight characters. A random password of 16 or more characters is recommended. Start the service from the directory containing the Compose file.

```bash
docker compose pull
docker compose up -d
```

The default configuration uses Linux host networking and listens only on `127.0.0.1:3780`. For access from other devices, configure an HTTPS reverse proxy on the same host. Adapt the domain and certificate paths in the [Nginx example](deploy/nginx.conf), then open your HTTPS domain in a browser.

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

## Building from source

### Android toolchain

Use Linux x86-64 with JDK 17, Android SDK command-line tools, Rust 1.88 or later, Bash, curl, GNU Make, XZ, GNU coreutils, and flock. Point `ANDROID_HOME` or `sdk.dir` in `android/local.properties` to your SDK. To build an ARM64 debug APK, start at the repository root.

```bash
sdkmanager 'platforms;android-37.2' 'ndk;30.0.16248370' 'cmake;4.4.5'
rustup target add aarch64-linux-android
cd android
./gradlew :app:assembleDebug
```

For an x86-64 emulator, run `rustup target add x86_64-linux-android`, then run `./gradlew :app:assembleDebug -Pmelora.debugAbi=x86_64` in `android/`. The first build downloads and verifies the FFmpeg sources. See the [audio library guide](android/tools/audio/README.md) for offline setup and rebuilds.

Debug and release builds can coexist. Release signing uses the environment variables `MELORA_KEYSTORE_PATH`, `MELORA_KEYSTORE_PASSWORD`, `MELORA_KEY_ALIAS`, and `MELORA_KEY_PASSWORD`. Keep keys and passwords out of Git.

### Web and server

The project uses Node.js 26.15.1 and Go 1.27.5. The Go module requires at least Go 1.26. Run these commands from the repository root.

```bash
npm ci
npm run build
```

The build produces the web assets in `apps/web/dist/` and two Linux server binaries, `dist/melora-linux-amd64` and `dist/melora-linux-arm64`.

### Source map

| Module | Role |
| --- | --- |
| [Android](android/app/src/main) | Kotlin and Jetpack Compose power the UI. Media3 coordinates playback. SQLite stores the user library and supports incremental writes. |
| [Decoding and output](android/app/src/main/cpp) | Local files, cached tracks, and online streams share a native FLAC decoder. This directory contains the FFmpeg JNI interface and USB audio output code. |
| [Rust DSP](android/app/src/main/rust) | PCM conversion, resampling, speed and pitch control, and audio effects. |
| [Web](apps/web) · [Server](apps/server) | React 19, TypeScript, and Vite on the client, Go and SQLite on the server. |
| [fnOS packages](packaging/fpk) · [Dockerfile](Dockerfile) · [Compose](docker-compose.yml) · [Deployment examples](deploy) | Packaging, container images, environment variables, and reverse proxy configuration. |

## Sources and terms of use

Melora ships without a music catalog or scripts for extracting audio from commercial services. Online results, covers, and lyrics come from external services. Only access content you have permission to use and import scripts you trust.

Android runs scripts in [QuickJS](android/quickjs-android) with request timeouts and response size limits. The Web / NAS server runs scripts in a separate worker and checks request destinations and redirects. Scripts use the host’s HTTP interface and have no direct access to host files, environment variables, shell commands, or native sockets.

Melora is [source-available for personal, educational, and non-commercial use](LICENSE). Commercial use, paid redistribution, and bundling unauthorized sources are prohibited. See the [disclaimer](DISCLAIMER.md) for usage terms and rights holder inquiries, and the [third-party notices](THIRD_PARTY_NOTICES.md) for component licenses.

## Acknowledgements

- Thanks to the authors and community of [LX Music](https://github.com/lyswhut/lx-music-desktop) (Apache-2.0). Parts of Melora’s catalog data structures and source extension protocol draw on their work.
- Thanks to the [LINUX.DO](https://linux.do) community.
---

<div align="center">
  <sub>💖Made with passion for music lovers.</sub>
</div>
