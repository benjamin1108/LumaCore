<p align="center">
  <strong>简体中文</strong>　·　<a href="README.en.md">English</a>　·　<a href="https://benjamin1108.github.io/LumaCore/">流光官网</a>　·　<a href="guides/installation.md">安装指南</a>
</p>

[![流光 Luma，今晚，看哪一部？海边的灯塔照亮了《潮汐之后》里的归人。](docs/images/banner.jpg)](https://benjamin1108.github.io/LumaCore/)

# 流光 Luma

**把迅雷、夸克和硬盘里的电影，放到电视上的同一面海报墙。** 拿起遥控器，按片名挑电影。昨晚那部还没看完，按一次确定就能接着看。

流光是一款面向 Android TV 的私人影院播放器。你提供自己的电影和剧集，流光负责把它们整理好。

## 一部电影，一张海报

还记得电影叫什么，却忘了存在哪个盘？流光会把匹配到同一部电影的不同版本收在一张海报下。新加入的作品排在前面，剧集按季、集展开。选中海报就能看简介和片长，从详情返回时，光标还在原来的位置。

[![海报墙示意图。两排海报里，《潮汐之后》只有一张海报，右上角标着 3 个版本。](docs/images/library.webp)](https://benjamin1108.github.io/LumaCore/#tour)

**想看哪个版本，点开再挑。** 比如《潮汐之后》在迅雷有一份 4K，在夸克有一份 1080p，硬盘里还有蓝光原盘。打开「切换版本」，三份都在。

**习惯按文件夹找，也可以。** 刚存下、还没匹配到海报的电影，可以在「目录」按新增时间找。预告片和花絮也留在这里。

## 昨晚停在第 42 分钟

再打开流光，屏幕上是上次那部电影的剧照、进度和剩余时间。按确定，回到当时看的版本。上次已经看完，就直接逛海报墙。更早没看完的片子，在「历史」里等你。

[![续播示意图。《潮汐之后》播放到 42 分钟，还剩 1 小时 10 分钟，默认选中继续播放。](docs/images/continue.webp)](https://benjamin1108.github.io/LumaCore/#resume)

## 听原声，让字幕落在合适的位置

- **音轨跟着影片走。** 能识别原始语言时，流光优先播放原声。手动换过配音，下次打开同一份文件还会记得。
- **让字幕跟上对白。** 有可用的内置字幕时间时，流光优先找节奏一致的在线字幕。对白总是慢半拍，也能边看边微调。
- **把画面留给电影。** 宽银幕影片下方有黑边时，可以把字幕往下移，单独调整第二行英文字号和文字背景的透明度。

<p align="center">
  <a href="docs/images/versions.webp"><img src="docs/images/versions.webp" width="48%" alt="版本选择示意图。对比迅雷、夸克和本机的三个版本。"></a>
  <a href="docs/images/subtitles.png"><img src="docs/images/subtitles.png" width="48%" alt="Android TV 实机截图。边看双语字幕边微调位置和背景透明度。"></a>
</p>

<sub>《潮汐之后》和海报墙里的片名、封面及观看记录为演示内容。字幕面板为实机测试截图。流光不附带影片。</sub>

## 开始使用

1. [在 Android TV 上安装流光](guides/installation.md)，在「设置 → 我的网盘」登录迅雷或夸克，也可以直接添加本地文件夹。
2. 想看海报和剧照，在「设置 → 海报与影片资料」填入自己的 TMDB 访问凭据。只想先看电影，直接打开「目录」即可。有多台电视时，可以[自建配置中心](server/README.md)，在「设置 → 配置服务器」配对并同步。
3. 回到「海报墙」，选一部电影按确定。播放时按遥控器下键调整字幕。

**Android TV** 已在 NVIDIA SHIELD TV、Sony BRAVIA 和 Google TV Streamer 上使用和测试。可查看[电视使用指南](guides/android-tv.md)。

**iPad 和 Apple TV** 目前是[独立预览版](apple/README.md)，可以浏览家庭服务器和播放列表。iPad 还可以从「文件」选片。迅雷、夸克的直接登录和在线字幕搜索目前仅限 Android TV。

[浏览中英文展示站](https://benjamin1108.github.io/LumaCore/)　·　[反馈使用体验](https://github.com/benjamin1108/LumaCore/issues)　·　[English](README.en.md)
