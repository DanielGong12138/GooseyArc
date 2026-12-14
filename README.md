# GooseyArc · Android development source

Copyright © 2026 Little Goosey

**开发快照，未发布正式版。** 本仓库包含 Android 应用、双核心、构建文件、修改和重链说明。此版本使用暂定版本号与正式包名进行本地验证。没有附带签名密钥、游戏、商业系统文件或私人开发历史。这里没有可供销售或提交审核的安装包。

**Development snapshot.** This is the source for local Android validation with the proposed Play identity. No binary release or store approval is implied. The provisional version code is not a verified Play Console record.

## 2026-12-14 · Development changes / 开发变更

更换 NDS 游戏时先检查卡带头和各执行段的实际范围。若拒绝新文件，原游戏和未写入磁盘的存档仍会保留。DSi 文件选择器增加结构检查，不能据此认定 DSi 可以引导。

The DS adapter checks cartridge header and executable bounds before replacing a running game. Rejected replacements preserve the active session and pending save. DSi selection validates file structure only. DSi boot remains unverified.


首次导入的游戏内存档按实际核心识别。重新进入同一游戏时等待前一次写入结束。手动退出遇到写入失败时可保留会话重试。自有 melonDS 适配器在异常停止后不再发出空白帧或保存快照。三种 ABI 均只重编本次修改的适配器。此快照没有生成正式安装包。

First imports preserve the cartridge save for the selected core. Reopening a game waits for pending writes, and a failed save on exit can be retried. The GooseyArc melonDS adapter stops emitting frames and snapshots after a fatal emulated system stop. This is a development update, with no signed release.

    ./gradlew :core:gamedata:test --tests '*SavOwnershipTest' :feature:game:testDebugUnitTest --tests '*CoreFailureTest' --tests '*GameSwitchLogicTest'

本次变更保护读档失败后的续玩文件和回溯历史。核心帧执行失败时停止该批次，存档缓冲区分配失败时中止读写。DSi 文件选择会拒绝非只读常规文件。DSi 引导和产品 JIT 均未开放。

Failed loads preserve the previous continue point and rewind timeline. A failed frame now stops the batch before publishing its output. Save transfers check JNI allocation failures. DSi file selection requires read-only regular files. DSi boot and product JIT remain disabled.

For the JVM failure and recovery tests run `./gradlew :feature:game:testDebugUnitTest --tests '*CoreFailureTest'`. The Android bridge test in `engine/runtime/src/androidTest/cpp/save_bridge_test.cpp` uses a synthetic JNI table. It does not require a game or player data.

修正 melonDS 读取只读即时存档时写回文件头的问题，调整长译文换行，区分官网与 Play 的发行检查。此开发快照只用于本地构建。正式签名配置、私有诊断记录和渠道管理工具不在其中。

This snapshot fixes a write to read-only state data in melonDS and updates long translations and distribution routing. See the [source changes](third_party/melonds/GOOSEYARC_MODIFICATIONS.md) and [file inventory](licenses/MELONDS-FILES.csv). Publisher pins are omitted. Both channels stay pending. Use your own key for local installation and relinking.

The publisher-only DSi constant audit referenced in the modification notes is outside the application build. It is not required to compile or relink this DS snapshot. No DSi system materials are provided.

## Build / 构建

Use a clean checkout with LF line endings (git -c core.autocrlf=false clone) or extract the ZIP into a short path. Check [SHA-256](SHA256SUMS.txt) before adding local files. Install JDK 17, Android SDK 36, NDK 28.2.13676358, CMake 3.22.1, Python 3 and the tools in [model preparation](tools/translation/README.md). Set JAVA_HOME and ANDROID_HOME. The wrapper pins Gradle 8.14.3. The SDK, public Maven dependencies, Gradle and upstream model inputs are obtained separately.

先按[模型准备步骤](tools/translation/README.md)生成并核验 bpe.gam、braille.gam 与 weights.gam，将 GOOSEYARC_TRANSLATION_DIR 指向包含 translation 子目录的资源根目录。构建时会校验三个文件。大型权重不打进安装包，用户可在应用内按需[下载固定版本](https://github.com/DanielGong12138/GooseyArc/releases/download/model-m2m100-418m-df94ff80014c/weights.gam)。转换和使用模型请保留 [M2M100](licenses/MIT-M2M100.txt) 及 [盲文模型](licenses/MIT-Braille.txt) 声明。

Point GOOSEYARC_TRANSLATION_DIR to the verified assets root containing the translation directory. In PowerShell, run from the checkout root.

    python -IB tools/translation/verify_assets.py $env:GOOSEYARC_TRANSLATION_DIR
    .\gradlew.bat "-Pgooseyarc.localPlayCandidate=true" :app:assemblePlayProduction :app:bundlePlayProduction :app:exportPlayRuntime

On Unix use bash gradlew with the same arguments. The unsigned APK and bundle are under app/build/outputs. Rebuild either static audio library from its own sources using [relinking](tools/relink/README.md). Use your own signing key with apksigner and a clean test profile. Never remove an installed app to resolve a signature mismatch. No vendor signing key or paid service is required to rebuild. The development option authorizes no distribution or store submission.

## Rights / 权利

Project code and original graphics are GPL-3.0-only within rights held, without warranty. No trademark permission or endorsement is implied. Claude and Codex assisted development. Third-party terms, credits and notices apply. Payment for an official build does not limit your rights to copy, modify, relink and redistribute under the applicable licences.

[GPL](LICENSE) · [Third parties](THIRD_PARTY_NOTICES.md) · [Brand sources](docs/brand/BRAND_ASSETS.md) · [mGBA](MGBA-NOTICES.md) · [melonDS](licenses/MELONDS-NOTICES.md) · [Teakra](TEAKRA-NOTICE.md) · [Source information](https://danielgong12138.github.io/GooseyArc-docs/source.html) · g07849090920@gmail.com
