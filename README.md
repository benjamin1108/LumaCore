# LumaCore

Headless Android TV cloud-drive & 4K playback engine for **Xunlei Drive (迅雷网盘)** and **Quark Cloud Drive (夸克网盘)**.  
All UI, themes, layouts, and custom views have been completely stripped so a frontend team can build a brand-new UI from scratch on top of a battle-tested core.

## Core Modules

### 1. Cloud Drive Auth & Catalog (`dev.luma.tv.drive`)
- **`XunleiAuth`** — Native Xunlei OAuth2 device-code QR login (`requestDeviceCode`, `pollDeviceToken`), optional password login, automatic `captcha_token` signing/refresh, automatic `access_token` refresh, and Android Keystore AES-GCM session persistence (`hasSession`, `loadSession`, `clearSession`, `restoreCatalog`).
- **`XunleiCatalog`** — Paginated directory listing (`list(parentId, cursor)`) and playable variant/original-file URL resolution (`variants(fileId, space)`).
- **`QuarkDrive`** — Native Quark CAS QR login (`requestQrToken`, `pollQrToken`), encrypted cookie persistence with automatic `__puus` refresh, paginated directory listing (`list(parentId, page)`), and original-file URL resolution (`resolveOriginalUrl(context, fid)`).
- **`QrCode`** — Zero-dependency ISO/IEC 18004 QR Code generator (`encode(text)` / `render(text, px)`).
- **`DeviceVault`** — Android Keystore AES-GCM encrypted key-value storage.
- **`SubtitleSearch`** — Online Xunlei subtitle search (`search(title, gcid, durationMs)`) and download with automatic charset transcoding (`download(context, hit)`).

### 2. Playback, Acceleration & Metadata (`dev.luma.tv`)
- **`LumaPlayerFactory`** — Builds a Media3 ExoPlayer 1.8.0 instance pre-wired with 6-thread parallel HTTP Range prefetching, 32 MiB RAM+disk ring cache, and movie audio attributes.
- **`ParallelHttpDataSource`** — Multi-connection HTTP Range streaming engine with slow-pipe circuit breaker, HTTP 503/429 exponential backoff, and live aggregate throughput (`currentBytesPerSecond()`).
- **`MediaHttp`** — High-concurrency OkHttp connection pool + `QUARK_NATIVE` cookie/referer auth interceptor.
- **`SidecarSubtitle`** — Zero-reload SRT / WebVTT / ASS subtitle parser & timeline cue lookup (`loadFromFileUri`, `cuesAt(positionMs)`).
- **`WatchHistory`** — Encrypted local watch-progress storage.
- **`CinemaPrefs`** — Playback preference persistence (speed, aspect mode, seek step, auto-next).
- **`MediaTitleParser`** & **`FolderMediaHelper`** — Pure filename parsing (title, year, SxxExx, specs) and sibling subtitle / episode queue helpers.

### 3. DLNA Cast Receiver (`dev.luma.tv.cast`)
- **`CastService`** / **`CastSession`** / **`Ssdp`** / **`UpnpRenderer`** / **`MiniHttp`** — Background DLNA/UPnP renderer. Register a UI callback via `CastService.setLauncher((context, media) -> ...)`.

## Offline Build

```powershell
$env:JAVA_HOME = (Resolve-Path .local-tools/jdk-17.0.2).Path
$env:GRADLE_USER_HOME = (Resolve-Path .local-tools/gradle-cache).Path
$env:ANDROID_USER_HOME = (Resolve-Path .local-tools/android-user).Path
& .local-tools/gradle-8.13/bin/gradle.bat --offline :app:assembleDebug :app:lintDebug
```
