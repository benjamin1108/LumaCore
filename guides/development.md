# LumaCore Android TV

[流光首页](../README.md) · [TV guide](android-tv.md) · [Device checks](../docs/android-tv-verification.md) · [Apple previews](../apple/README.md)

## Tri-Theme 10-Foot Design System (`dev.luma.tv.ui`)

Use **Settings › Visual Theme** to switch themes at runtime. The top bar shows the time next to the five navigation tabs.

1. **曜石 Obsidian** — Pure OLED darkroom cinema (`#000000`), frosted smoked glass, zero artificial color accents, `1.05×` parallax white-rim card focus, and pure-white button inversion.
2. **墨白 Monolith** — Braun / Swiss editorial 12-column hairline grid (`#0D0D0D`), oversized thin tabular numerics, monochrome viewfinder reticles, warm-ivory `#ECEAE4` focus inversion blocks with `#FF4F1A` Signal Orange guide bars, and an instrument-matrix player OSD.
3. **流光 Aurora** — Dynamic multi-orb ambient light field (`AuroraBackdropView`) smoothly cross-fading to match the focused media's palette, visionOS translucent glass capsules, and Luma's `#5EEAD4 → #818CF8 → #E879F9` gradient chrome.

## Application Screens (`dev.luma.tv`)

- **`MainActivity`** — Library, Directory, Discover, History and Settings. The library groups indexed playable works and keeps editions accessible. Directory preserves storage paths.
- **`DiscoveryTab` and `DiscoverySettingsActivity`** — The Discover tab is a native TV view. Member accounts are configured separately from metadata providers and cloud drives. See the [Android TV product requirements and acceptance cases](../docs/android-tv-library-discovery-prd.md).
- **`BrowserActivity`** — Dual-pane Series Detail & infinite-paginated Directory Browser across Xunlei, Quark, Local Storage, USB OTG volumes, and SAF Document Trees, with automatic sibling `.srt/.ass/.vtt` matching and natural episode sorting.
- **`AuthActivity`** — Native Xunlei OAuth2 device-code QR + password login and Quark CAS QR login with live 3-step polling status and countdown refresh.
- **`PlaybackActivity`** — Hardware `SurfaceView` 4K HDR/DV player with live multi-connection throughput HUD, automatic expired-CDN link re-signing, dual embedded + zero-reload sidecar/cloud/online subtitle engine (`±0.1s` / `±0.5s` real-time sync offset preview), multi-audio & multi-variant switching, and episode auto-next queue.
- **`CastStudioActivity`** — Dedicated DLNA/UPnP renderer dashboard displaying live SSDP/HTTP endpoint and active phone casting session.

## Core Engine Modules

### 1. Cloud Drive Auth & Catalog (`dev.luma.tv.drive`)
- **`XunleiAuth`** — Native Xunlei OAuth2 device-code QR login (`requestDeviceCode`, `pollDeviceToken`), optional password login, automatic `captcha_token` signing/refresh, automatic `access_token` refresh, and Android Keystore AES-GCM session persistence (`hasSession`, `loadSession`, `clearSession`, `restoreCatalog`).
- **`XunleiCatalog`** — Paginated directory listing (`list(parentId, cursor)`) and playable variant/original-file URL resolution (`variants(fileId, space)`).
- **`QuarkDrive`** — Native Quark CAS QR login (`requestQrToken`, `pollQrToken`), encrypted cookie persistence with automatic `__puus` refresh, paginated directory listing (`list(parentId, page)`), and original-file URL resolution (`resolveOriginalUrl(context, fid)`).
- **`QrCode`** — Zero-dependency ISO/IEC 18004 QR Code generator (`encode(text)` / `render(text, px)`).
- **`DeviceVault`** — Android Keystore AES-GCM encrypted key-value storage.
- **`SubtitleSearch`** — Online Xunlei subtitle search (`search(title, gcid, durationMs)`) and download with automatic charset transcoding (`download(context, hit)`).

### 2. Playback, Acceleration & Metadata (`dev.luma.tv`)
- **`LumaPlayerFactory`** — Builds a Media3 ExoPlayer 1.8.0 instance pre-wired with multi-connection parallel HTTP Range prefetching, 32 MiB RAM+disk ring cache, and movie audio attributes.
- **`ParallelHttpDataSource`** — Multi-connection HTTP Range streaming engine with slow-pipe circuit breaker, HTTP 503/429 exponential backoff, and live aggregate throughput (`currentBytesPerSecond()`).
- **`MediaHttp`** — High-concurrency OkHttp connection pool + `QUARK_NATIVE` cookie/referer auth interceptor.
- **`SidecarSubtitle`** & **`CoreBridge`** — Zero-reload SRT / WebVTT / ASS subtitle parser & timeline cue lookup across `file://`, `content://`, and cloud sidecar streams.
- **`WatchHistory`** & **`CinemaPrefs`** — Encrypted local watch-progress storage and theme/playback preference persistence.
- **`MediaTitleParser`** & **`FolderMediaHelper`** — Pure filename parsing (title, year, SxxExx, specs) and sibling subtitle / episode queue helpers.

### 3. DLNA Cast Receiver (`dev.luma.tv.cast`)
- **`CastService`** / **`CastSession`** / **`Ssdp`** / **`UpnpRenderer`** / **`MiniHttp`** — Background DLNA/UPnP renderer wired to `PlaybackActivity`.

## Offline Build

```powershell
$env:JAVA_HOME = (Resolve-Path .local-tools/jdk-17.0.2).Path
$env:GRADLE_USER_HOME = (Resolve-Path .local-tools/gradle-cache).Path
$env:ANDROID_USER_HOME = (Resolve-Path .local-tools/android-user).Path
& .local-tools/gradle-8.13/bin/gradle.bat --offline :app:assembleDebug :app:lintDebug
```
