# 安装流光 · Install Luma

[中文首页](../README.md) · [English](#english) · [iPad / Apple TV](../apple/README.md)

## Android TV

流光目前以源码提供。仓库暂未发布可直接下载的电视安装包。已经装好流光的用户可以直接看[第一次打开](android-tv.md#第一次打开)。

1. 在电脑上下载或克隆 [LumaCore](https://github.com/benjamin1108/LumaCore)，用 Android Studio 打开包含 `settings.gradle` 的根目录。使用 JDK 17，按提示安装 Android SDK 36 并完成同步。
2. 在 Android Studio 中选择 `app`，连接并选中自己的 Android TV 设备，按 Run 安装。也可以在项目根目录运行 `./gradlew :app:assembleDebug`，Windows 使用 `.\gradlew.bat :app:assembleDebug`。
3. 手动安装时，生成的文件在 `app/build/outputs/apk/debug/app-debug.apk`。将电视连接到 ADB 后，用 `adb -s SERIAL install -r app/build/outputs/apk/debug/app-debug.apk` 安装。将 `SERIAL` 换成 `adb devices` 中这台电视的标识。

更新时请沿用原安装包的签名。若提示签名不一致，请先核对签名和安装来源，卸载会清除本机设置、登录和观看进度。

## English

Luma currently ships as source code. There is no prebuilt Android TV download in this repository. If you already have the app, skip to [your first movie night](../README.en.md#your-first-movie-night).

1. Download or clone [LumaCore](https://github.com/benjamin1108/LumaCore). Open the folder containing `settings.gradle` in Android Studio. Use JDK 17 and install Android SDK 36 when prompted.
2. Once the project syncs, choose the `app` configuration, connect your Android TV device, select it and press Run. To build separately, run `./gradlew :app:assembleDebug` from the project root, or `.\gradlew.bat :app:assembleDebug` on Windows.
3. To install the resulting package on a connected TV, run `adb -s SERIAL install -r app/build/outputs/apk/debug/app-debug.apk`. Replace `SERIAL` with the TV’s identifier from `adb devices`.

Use the same signing key for updates. If the signatures differ, check the original build first. Uninstalling removes settings, sign-ins and viewing progress from that TV.

## iPad / Apple TV

iPad 和 Apple TV 为预览版，安装需要 Mac 和 Xcode。详见 [Apple 安装说明](../apple/README.md#在自己的设备安装)。

The two preview apps require a Mac and Xcode. Open [the Apple project](../apple/) in Xcode, select LumaPad or LumaTV, choose your signing team and paired device, then press Run. See the [Apple guide in Chinese](../apple/README.md).
