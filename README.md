# 流光 Luma (LumaCore TV Player)

Production-grade Android TV cloud-drive & 4K home-theater player powered by **LumaCore** — featuring native **Xunlei Drive (迅雷云盘)** & **Quark Cloud Drive (夸克网盘)** direct 4K streaming, 6-thread parallel HTTP Range acceleration, zero-reload real-time subtitles, DLNA/UPnP cast receiving, and a live-switchable **Tri-Theme 10-foot UI**.

## iPad 和 Apple TV

iPadOS 和 tvOS 的原生预览版位于 `apple/`，共用影片归并、目录、同步和系统播放器。iPad 另支持系统文件选择器。两个 Xcode 目标、签名安装步骤和家庭局域网验收片源见 [Apple 版安装说明](apple/README.md)。

## Android TV 验收

[真机验收记录与待验证问题](docs/android-tv-verification.md)包含 SHIELD、Sony BRAVIA 和 Google TV Streamer 的安装与回归结果，以及影库性能、遥控器翻页、详情页布局、字幕对齐、网盘重登录和本机小文件过滤的复测步骤。

## 电视端字幕与播放

使用 TrueHD 音轨时，如果画面一直正常、声音却反复中断，可以在播放菜单的「音轨」里开启「TrueHD 兼容模式」。切换时会从当前位置重新准备播放。开启后由播放设备解码同一条音轨，向电视输出 PCM，电视不再收到 Atmos 对象信息。视频画质、HDR 和字幕选择保持不变。关闭后恢复自动输出。

兼容模式默认关闭，按账号和文件单独记忆。其他影片和本片的其他格式音轨不受这个开关影响。切换后可在播放信息里查看 TrueHD 实际使用「直通」还是「PCM 输出」。本机解码不可用时会尝试一次自动输出。

播放中按遥控器下键打开「字幕」。播放器会分别采集各条内置对白轨最早读到的最多 8 个时间点，优先使用原时间轴就吻合的在线字幕。只有多句对白能证明存在一致的固定偏移时才自动校准。在线列表可查看「时间吻合」或「可校准」。

片头或回顾可能因版本不同而增删。仅凭开头的时间点，自动校准最多提前或延后 10 秒。用户仍可手动调整到正负 120 秒，手动调整后本次播放不会再自动改动这份字幕。续播保留已选字幕文件，重新检查时间轴，丢弃 3.1.4 缓存的自动偏移。

有些双语 SRT 先写完整部英文，再从片头写整部中文。播放器会检查两段的语言、每句起止时间和全片的一致性。只有两段绝大多数对白都相差同一个固定值时，才在内存中将英文对齐到中文。随后再与原片内置轨核对，手动微调也会同时移动两行。原字幕文件保持不变。

比对最多等待约 5 秒。缺少可读的内置时间、片头尚未缓冲够对白、片段下载失败或剪辑差异过大时，会保留原有选择顺序或时间。缓冲到更多对白后会重新检查临时自动选择。校准只处理固定偏移，无法消除不同剪辑或不同帧率带来的逐段漂移。

在播放中的「字幕」或首页「设置」里可调整以下两项，电视会保存设置。

- **底部微调** 默认距底 0.8% 屏高。按左键下移，右键上移，单次移动 0.1%，长按加快，按确定复位。底部对白可贴到屏幕下沿。双语能否完整放进黑边取决于片幅、字号和行数。控制条打开时字幕临时上移，关闭后恢复。
- **字幕背景透明度** 按左右键调整文字背景，或按确定选取。0% 为黑色实底，100% 为全透明。位图字幕保留原始图像，带位置标记的招牌或特效字幕保留原有排版。

下载速度与画质标记一起显示在左侧。全屏按左右键可连续快退或快进，浮层显示本次累计跳转量、目标时间和进度。应用内提示在下方居中显示。

## 上次观看与历史

从电视桌面打开流光时，只检查最近一次播放。上次已播满 10 秒、总时长已知且还剩至少 4 秒时，首页显示该集或该版本的剧照、进度和剩余时间。按确定继续播放，按返回或选「海报墙」浏览片库。应用不会自行开播。

上次已经看完、只打开了几秒、记录不完整或片源已确认从网盘移除时，直接进入海报墙。更早的未看完影片仍可在「历史」中筛选。历史页支持方向键浏览和长按卡片管理单条记录。

## 海报墙

首页和影片详情共用一张全屏剧照。背景延伸到顶栏后方，文字、按钮和海报焦点留在安全区内。选中海报按确定即可查看详情，按返回回到刚才的卡片。

打开流光即可浏览已登录的迅雷、夸克，以及电视允许访问的本机视频、授权文件夹和收藏串流。应用每次启动或从后台回到前台都会核对片源。海报墙的「同步状态」可查看进度，也可通过「设置 → 同步片库 → 立即同步」手动更新。一个来源完整扫描成功后，会从海报墙移除已删除的片源，同一作品的其他版本仍可播放。

海报墙默认按「最近添加」排列，新增版本或剧集也会将对应作品排到前面。「目录」可以切换按新增时间或名称排序，目录排在文件前面。迅雷、夸克使用网盘创建时间，本机媒体库使用入库时间。授权目录使用存储提供方返回的修改时间；海报墙在来源没有提供时间时保留首次收录时间。

同一作品共用一张海报。详情中的「切换版本」列出来源、原文件名、大小和文件名标注的影音规格。剧集按季、集组织。默认优先选择高规格版本，有观看记录时优先恢复看过的版本。

播放器按文件记住手动选择的音轨。首次播放多音轨影片时，会优先选取与作品原始语言相符的正片音轨。缺少影片资料时，使用文件标注的原声、主音轨或默认轨。

海报墙会跳过样片、预告片、花絮和明确的推广片。同一目录里带相同站点标记、只有连续编号的成组短片也会隐藏。上述文件仍可从「目录」打开。未匹配到 TMDB 的正片可以在海报墙上选择并手动匹配。

文件名不足以区分同名作品时，海报墙会结合相关发行目录、地区译名、上映年份和可取得的片长核对 TMDB。迅雷片源还会按文件 GCID 查询字幕，从字幕文件名提取片名和季集线索。剧集会核对收录的季集范围。证据仍有冲突时，保留文件供手动匹配。手动指定的 TMDB 编号优先。

在「设置 → 海报与影片资料」输入自己的 TMDB API Read Access Token，即可匹配中文资料、海报、背景图、演职员和电影合集。电影与剧集分别匹配，翻拍片按年份区分；匹配到相同 TMDB 作品的不同片名会自动合并。详情中的「匹配」支持按 TMDB 编号校正。Fanart.tv 个人密钥或项目密钥可补充艺术素材，OMDb 密钥可补充评分。资料与图片主机可独立设置 HTTPS 镜像。凭据通过电视的 Android Keystore 加密保存。

## Tri-Theme 10-Foot Design System (`dev.luma.tv.ui`)

Switch instantaneously at runtime from the top bar (`主题` pill) or **Settings › Visual Theme** with zero restart flicker:

1. **曜石 Obsidian** — Pure OLED darkroom cinema (`#000000`), frosted smoked glass, zero artificial color accents, `1.05×` parallax white-rim card focus, and pure-white button inversion.
2. **墨白 Monolith** — Braun / Swiss editorial 12-column hairline grid (`#0D0D0D`), oversized thin tabular numerics, monochrome viewfinder reticles, warm-ivory `#ECEAE4` focus inversion blocks with `#FF4F1A` Signal Orange guide bars, and an instrument-matrix player OSD.
3. **流光 Aurora** — Dynamic multi-orb ambient light field (`AuroraBackdropView`) smoothly cross-fading to match the focused media's palette, visionOS translucent glass capsules, and Luma's `#5EEAD4 → #818CF8 → #E879F9` gradient chrome.

## Application Screens (`dev.luma.tv`)

- **`MainActivity`** — Cross-source poster wall, secondary directory browser entry, filterable watch history and tri-theme settings.
- **`BrowserActivity`** — Dual-pane Series Detail & infinite-paginated Directory Browser across Xunlei, Quark, Local Storage, USB OTG volumes, and SAF Document Trees, with automatic sibling `.srt/.ass/.vtt` matching and natural episode sorting.
- **`AuthActivity`** — Native Xunlei OAuth2 device-code QR + password login and Quark CAS QR login with live 3-step polling status and countdown refresh.
- **`PlaybackActivity`** — Hardware `SurfaceView` 4K HDR/DV player with live 6-thread throughput HUD, automatic expired-CDN link re-signing, dual embedded + zero-reload sidecar/cloud/online subtitle engine (`±0.1s` / `±0.5s` real-time sync offset preview), multi-audio & multi-variant switching, and episode auto-next queue.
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
- **`LumaPlayerFactory`** — Builds a Media3 ExoPlayer 1.8.0 instance pre-wired with 6-thread parallel HTTP Range prefetching, 32 MiB RAM+disk ring cache, and movie audio attributes.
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
