# GooseyArc 1.0.6 · Android website edition

Copyright © 2026 Little Goosey

**官网版 · Website APK** · com.gooseyarc.emulator · versionCode 7

## 1.0.6 · 2026-12-16

新增 FC / NES 平台、游戏减速与逐帧操作、存档迁移和应用内更新。改进 NDS 下屏触控、金手指和大容量卡带兼容性。优化中、英、日、西语整段对白翻译。导入存档前请先核对游戏和备份，升级时保留原应用。

Adds FC / NES games, slow motion and frame stepping, save migration and in-app updates. Improves DS touch input, cheat support, large cartridge handling and translation of complete dialogue in Chinese, English, Japanese and Spanish. Check the game and backup before importing a save. Update without uninstalling.

## 1.0.5 · 2026-12-15

横屏并排显示的两块 NDS 屏幕按安全区放大，保留按键透明度和自定义位置。大小屏可互换，在触控笔设置里可开启下屏触控优先。修复安卓系统时间读取，并补充部分 GBA 改版卡带的时钟识别。遇到旧的时钟警告请先在游戏内保存，再从普通存档重新启动。

Side-by-side DS screens now use the available landscape width. Swap adjusted displays and enable lower-screen touch priority in Stylus settings to tap through buttons. This update fixes Android clock reads and recognizes additional GBA clock cartridges. Save in the game and restart from the normal save if a previous warning persists.

## 1.0.4 · 2026-12-15

官网版改善手柄按键映射、低分辨率英文识别与断句、NDS 电池存档与双屏出帧。新增 NDS Action Replay 主内存写入与条件判断，建议先备份存档。GBA 原速音乐仅面向可识别的 MP2K 音乐驱动，其他游戏沿用现有音频处理。请在检查更新后从原订单下载并覆盖安装，勿卸载旧版。

This website update improves gamepad mapping, compact English text recognition and dialogue wrapping, and NDS save handling. NDS Action Replay supports direct RAM writes and conditions. Back up saves before use. Normal-speed music during fast-forward targets supported GBA MP2K drivers only. Other games retain the existing audio path. Open Check for updates and download from the original order. Install over the existing app without uninstalling.

## 1.0.3 · 2026-12-15

官网版新增空白处长按临时加速，改善保调播放及录音。翻译页可直接识别当前画面并翻译。语言包可从官网下载并续传，也可从 GitHub 获取或手动导入，整包 SHA-256 保持不变。1.0.2 用户从激活页或关于页检查更新，进入原订单覆盖安装。无需卸载或重复购买。

Hold an unused area to speed up temporarily. Original-pitch mode now applies to both playback and recording. Scan and translate a frame in one step. The optional pack uses verified 16 MiB blocks from GooseyArc with resume, GitHub and file import remain available. The complete model hash is unchanged. Use Check for updates in 1.0.2 to open your order and install over the existing app.

## 1.0.2 · 2026-12-15

官网版新增「检查更新」，可从激活页和关于页按需打开。通过官网原订单下载后覆盖安装，无需卸载。若应用无法联网，可用系统浏览器验证购买，核对本机编号后返回应用或粘贴签名回执。回执绑定当前设备及本次安装请求，有效窗口为 20 分钟。请勿分享验证链接或回执。既有离线激活和两台设备规则不变。

Use Check for updates on the activation or About screen to view the current website release. Download from the original order and install over the existing version. If the app cannot connect, verify your purchase in the browser, check your device reference, then return to the app or paste the signed receipt. Each request is bound to this device and installation for 20 minutes. Never share links or receipts. The device limit and offline access are unchanged.

## 1.0.1 · 2026-12-15

仅官网版新增购买邮箱首次验证。每个购买邮箱可同时绑定 2 台设备。每次安装验证一次，之后永久离线可用。重装或清除应用数据需重新验证。同一签名、设备和 Android 用户下的同一设备标识不重复占位。应用发送 Android ID 的域分隔 SHA-256 摘要用于匹配，不发送原始标识。可在我的订单验证邮箱后自助解绑，解绑不远程停用以前的离线副本。Play 的入口未加入此验证。没有修改模拟器核心、模型或游戏文件格式。

The website build verifies a purchase email on the first launch of each installation. Two linked devices per purchase email. The service matches a domain-separated SHA-256 digest of the Android ID scoped to the signing key, Android user and device. The original identifier stays on the device. Verified buyers can unlink devices in My orders. This frees a slot without remotely deactivating offline installations. Subsequent starts work offline. Reinstallation or clearing app data requires a fresh verification. Play keeps its own entry point. The cores, models and save formats are unchanged.

## 自行构建 / Independent builds

官网验证用于官方交付服务，不改变 GPL 及第三方许可。自行修改、替换音频库、重链、编译、自签及依法再分发无需获得商家密钥或购买订单。可在个人源码副本中移除 app/src/webProduction 目录里的专用入口，继承公开的主程序入口，再按下方相同步骤构建。请在独立设备或用户环境中安装，注意保护存档。

The official delivery service does not change any rights under the GPL or the component licences. For a self-built app independent of the storefront, omit the website-only launcher overlay in app/src/webProduction from your own source copy. The standard launcher in app/src/main remains available. Follow the same build and self-signing steps below. No publisher key or payment is needed. Use a separate test device or profile to protect existing data.

## Build / 构建

Use a clean checkout with LF line endings (git -c core.autocrlf=false clone) or extract the ZIP into a short path. Check [SHA-256](SHA256SUMS.txt) before adding local files. Install JDK 17, Android SDK 36, NDK 28.2.13676358, CMake 3.22.1, Python 3 and the tools in [model preparation](tools/translation/README.md). Set JAVA_HOME and ANDROID_HOME. The wrapper pins Gradle 8.14.3. The SDK, public Maven dependencies, Gradle and upstream model inputs are obtained separately.

先按[模型准备步骤](tools/translation/README.md)生成并核验 bpe.gam、braille.gam 与 weights.gam，将 GOOSEYARC_TRANSLATION_DIR 指向包含 translation 子目录的资源根目录。构建时会校验三个文件。大型权重不打进安装包，用户可在应用内按需[下载固定版本](https://github.com/DanielGong12138/GooseyArc/releases/download/model-m2m100-418m-df94ff80014c/weights.gam)。转换和使用模型请保留 [M2M100](licenses/MIT-M2M100.txt) 及 [盲文模型](licenses/MIT-Braille.txt) 声明。

Point GOOSEYARC_TRANSLATION_DIR to the verified assets root containing the translation directory. In PowerShell, run from the checkout root.

    python -IB tools/translation/verify_assets.py $env:GOOSEYARC_TRANSLATION_DIR
    .\gradlew.bat "-Pkotlin.project.persistent.dir=$($PWD.Path)/../ga-kotlin" :app:assembleWebProduction :app:exportWebRuntime

Kotlin 会话目录须在解压的源码目录之外。请给独立构建各自分配不同目录。

On Unix use `bash gradlew "-Pkotlin.project.persistent.dir=$PWD/../ga-kotlin" :app:assembleWebProduction :app:exportWebRuntime`. Keep Kotlin session files outside an extracted source tree to prevent the licence scanner from treating them as project files. The unsigned file is app/build/outputs/apk/web/production/app-web-production-unsigned.apk. Rebuild either static audio library from its own sources using [relinking](tools/relink/README.md). Use your own signing key with apksigner and a clean test profile. Never remove an installed app to resolve a signature mismatch. No vendor signing key or paid service is required to rebuild.

## Rights / 权利

Project code and original graphics are GPL-3.0-only within rights held, without warranty. No trademark permission or endorsement is implied. Claude and Codex assisted development. Third-party terms, credits and notices apply. Payment for an official build does not limit your rights to copy, modify, relink and redistribute under the applicable licences.

[GPL](LICENSE) · [Third parties](THIRD_PARTY_NOTICES.md) · [Brand sources](docs/brand/BRAND_ASSETS.md) · [FC](third_party/binjnes/CHANGES.md) · [MIT](licenses/MIT-binjnes.txt) · [mGBA](MGBA-NOTICES.md) · [melonDS](licenses/MELONDS-NOTICES.md) · [Teakra](TEAKRA-NOTICE.md) · [Source information](https://gooseyarc.com/en/source/) · g07849090920@gmail.com
