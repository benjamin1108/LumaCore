# LumaCore for iPad and Apple TV

Apple 预览版 0.1.0（构建号 1）提供两个原生应用。iPad 使用触控和系统「文件」选择器，Apple TV 使用 Siri Remote。工程使用 SwiftUI、AVKit 和 Foundation，打开后可以直接选择目标。构建无需第三方包或影片资料密钥。

| 设备 | Xcode Scheme | 最低系统 | 可以添加的片源 |
| --- | --- | --- | --- |
| iPad | LumaPad | iPadOS 16 | 系统「文件」中的文件或文件夹、WebDAV、M3U 片单、视频或 HLS 地址 |
| Apple TV | LumaTV | tvOS 16 | WebDAV、M3U 片单、视频或 HLS 地址 |

## 0.1.0 验证记录

| 平台 | 已完成 | 待在 Mac 或设备上验证 |
| --- | --- | --- |
| iPadOS | 原生工程、触控界面、文件选择和播放入口已实现，arm64 iPadOS 目标通过 Swift 语法检查 | Xcode 编译链接、签名安装、文件授权、画面和音轨 |
| tvOS | 原生工程、遥控器界面、分层图标和播放入口已实现，arm64 tvOS 目标通过 Swift 语法检查 | Xcode 编译链接、签名安装、遥控器焦点、画面和音轨 |
| 两端共享片库 | Windows 上已编译并运行实际的片源读取器和片库控制器。一次完整测试分别添加 WebDAV 和 M3U、将四个版本合并、保存并重读音轨及进度、在同步失败时保留片库、重启后移除已删除版本并拒绝从旧条目播放 | Apple 钥匙串和 AVKit 由真机验收覆盖。命令行测试使用临时凭据存储 |

本次交付环境只有 Windows Swift 工具链。交付包包含 Xcode 工程、构建脚本和验收媒体，Apple 应用二进制和签名安装包需要在 macOS 上生成。两台 Apple 设备本次均未安装。

## 在自己的设备安装

1. 在 Mac 上安装 Xcode 16 或更新版本。在 Xcode 的 Settings → Components 中安装要构建的平台。终端用 `xcodebuild -showsdks` 检查是否有 `iphoneos` 和 `appletvos`。
2. 双击 `LumaCore.xcodeproj`。在 Xcode 的 Settings → Accounts 添加自己的 Apple 账号，然后在相应 Target 的 Signing & Capabilities 选择自己的 Team。勾选 Automatically manage signing。如果默认的 Bundle Identifier 已被占用，请改成自己团队下的唯一标识。
3. iPad 通过 USB 或已配对的无线连接接入 Mac，在设备上确认信任并按系统提示开启开发者模式。Apple TV 与 Mac 接入同一局域网，在 Apple TV 的「设置 → 遥控器与设备 → 遥控器 App 与设备」打开配对界面，在 Xcode 的 Window → Devices and Simulators 选择 Apple TV 并完成配对。
4. 在 Xcode 顶部选择 `LumaPad` 和自己的 iPad，或选择 `LumaTV` 和自己的 Apple TV，按 ⌘R。Xcode 会为所选设备签名、安装并打开应用。首次访问家庭服务器时，允许本地网络访问。

## 构建可归档的应用包

在仓库根目录打开终端，依次运行以下命令。如果手中是独立工程压缩包，在解压后包含 `apple` 文件夹的目录运行即可。

```bash
bash apple/check.sh
bash apple/build.sh both device
```

第一条命令编译共享 Swift 代码，启动本机 WebDAV 和 M3U 测试服务，读取索引并验证视频响应。第二条命令分别用 iPadOS 和 tvOS 的设备 SDK 构建 Release，检查可执行文件、资源以及目标平台，然后将两份未签名的 `.app.zip` 和 SHA-256 清单写入 `build/apple/`。个人真机使用上面的 Xcode 签名流程安装。已签名的分发包可在 Xcode 中通过 Product → Archive 和 Organizer 导出，具体方式取决于团队的签名资格。

需要模拟器产物时运行 `bash apple/build.sh both simulator`。也可用 `ipad` 或 `tv` 单独选择平台。GitHub Actions 的 **Build Apple apps** 工作流可手动运行同样的检查和构建，成功后在该次运行的 Artifacts 中提供两套产物和校验清单。

## 第一次播放

1. 打开「片源 → 添加片源」。有 NAS 时填入 WebDAV 的目录地址。带账号和密码的 WebDAV 需要有效的 HTTPS。已有媒体片单时选择「M3U 片单」并填入片单地址。iPad 也能直接选取「文件」中可访问的媒体文件或文件夹。
2. 打开「海报墙」。首页按最近添加排列，同一作品的不同文件可以从详情中选择。剧集结合季、集编号排序。点击某一版本进入系统播放器，在播放控制中可选内嵌音轨和字幕。已识别原始语言的影片优先选择该语言，手动修改的音轨和观看进度按文件保存。
3. 「目录」支持按名称或新增时间排序。样片、预告、成组的站点编号短片和蓝光分段保留在目录中。「片源 → 立即同步」重新读取片源，应用回到前台也会检查。完整同步会移除已消失的文件，读取失败会保留上一次完整片库。
4. 可在「片源 → 影片资料」填写个人 TMDB API Read Access Token，获取中文片名、简介、海报、背景和原始语言。没有令牌也可通过文件名和 M3U 提供的封面浏览播放。WebDAV 密码和资料令牌保存在本设备钥匙串中。

Android TV 上已有的迅雷、夸克会话不会迁移到 Apple 应用。此预览版可读取通过 WebDAV 暴露的网盘目录以及有效的媒体片单，尚未移植这两个网盘的原生扫码登录、蓝光原盘播放、外挂字幕搜索、Fanart.tv 和 OMDb。解码能力取决于系统 AVPlayer，建议用 H.264/AAC 的 MP4 或 HLS 开始真机验收。tvOS 可回收本地缓存，片源配置保存在钥匙串中，可重新同步恢复片库。

## 两台设备共用一份 TMDB 凭据

在自己控制、需要授权的 HTTPS WebDAV 目录根部保存一份 `poster-providers.json`，保留给自己的账号读取。文件使用与 Android 恢复工具相同的 `tmdbToken` 字段，也可以保留已有的其他服务字段。

```json
{"tmdbToken":"替换为自己的 TMDB Read Access Token 或 API Key"}
```

在两台设备分别添加这个 WebDAV 片源，再到「片源 → 影片资料」选择「从该片源同步资料配置」。之后只需改服务器上的一份文件。应用启动、回到前台或手动同步时会读取更新，并在本机钥匙串保留最近一次有效凭据。共享文件读取失败时可继续使用原凭据。重新安装后，如果需要重新添加片源，选回同一目录即可。

## 用随附媒体做真机验收

在同一局域网的 Mac 上执行以下命令。服务提供随工程附带的约一分钟 H.264 测试视频、两种版本的目录项和一个样片。视频的三条 AAC 测试音轨分别标记为中文、英语和意大利语。

```bash
python3 apple/Tests/fixture.py --bind 0.0.0.0 --port 8898
```

在终端用 `scutil --get LocalHostName` 查看 Mac 名称。将下面的 `my-mac` 替换为实际名称。先添加 M3U，再添加 WebDAV，即可同时检查两个来源的归并。

| 入口 | 输入或动作 | 预期结果 |
| --- | --- | --- |
| 片源 → M3U 片单 | `http://my-mac.local:8898/movies.m3u` | 海报墙出现 Luma Test，两种版本共用一张卡 |
| 片源 → WebDAV | `http://my-mac.local:8898/dav/`，留空账号和密码 | 同一张卡列出两个来源共四个文件，目录的 Films 下可看到 Sample |
| 详情 → M3U 版本 | 播放，切换到意大利语，在结束前关闭，再从历史打开同一版本 | 片单标记原声为英语，初播应选英语，然后恢复意大利语和上次进度 |
| iPad 的文件选择器 | 选取随附的 `Tests/Fixtures/Clip.mp4` | 本地文件可以从目录进入播放器 |

如果 macOS 弹出防火墙提示，请允许测试服务接收本地网络连接。测试结束后在运行服务的终端按 Ctrl-C。

也可用 `lumacore://add?kind=playlist&name=...&url=...` 打开预填的添加页面。URL 参数应使用百分号编码，应用会让用户确认添加。可用的 kind 为 `playlist`、`webDAV` 和 `stream`。
