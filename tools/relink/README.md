<!-- SPDX-License-Identifier: GPL-3.0-only -->
# 在 Android 上替换两套 blip_buf 并重建

此开发快照可以独立构建并签名 arm64 音频诊断应用，逐个替换和复原两个核心中的 blip_buf。本快照另含完整 Android 应用的构建源码，请参阅根目录 README.md。两条路径都不需要原开发者的签名密钥。

This development snapshot supports the standalone arm64 diagnostic APKs. Run the PowerShell commands below from the extracted archive root with LF line endings. Each core is rebuilt, instrumented and restored. Both test programs are generated locally from their source. No game image, firmware, model or developer signing key is required. The final section applies only to a complete application source package.

## 文件与工具

请从开发快照根目录执行以下 PowerShell 命令。下载 ZIP 解压后按 [SHA-256 清单](../../SHA256SUMS.txt) 校验，或使用 git -c core.autocrlf=false clone 保留 LF 行尾。诊断构建只需两套核心及其适配器、engine/abi、tools/relink 和 [GBA](../make_code_test_roms.py)、[NDS](../make_nds_test_rom.py) 自制测试程序生成器。无需下载额外游戏、固件、模型或应用签名密钥。两套库随各自核心静态编入对应共享库，互不共用。

| 核心 | 可替换源文件 | 链接目标 |
| --- | --- | --- |
| mGBA | `third_party/mgba/src/third-party/blip_buf/blip_buf.c` | `libga_mgba.so` |
| melonDS | `third_party/melonds/src/blip-buf/blip_buf.c` | `libga_melonds.so` |

接口和头文件须与调用方兼容。两份 blip_buf 各自保留 LGPL-2.1-or-later 及原作者声明，见其源文件头、[第三方声明](../../THIRD_PARTY_NOTICES.md)和 [licenses](../../licenses)。本目录自有脚本和诊断宿主为 GPL-3.0-only。编辑或分发修改版时保留原始声明，分别记录修改内容及日期。

诊断脚本使用 Windows x64、Python 3.8 以上、JDK 17、Android SDK Platform 36、Build Tools 36.0.0、Platform Tools、CMake 3.22.1 和 NDK 28.2.13676358。仅使用本地安装的工具和仓库源码。把路径改成自己的实际目录。工作根应位于源码目录以外，尽量短，每次选择新的工作根。不要指定含个人文件的路径。

```powershell
$env:ANDROID_HOME = 'D:/Android/sdk'
$env:JAVA_HOME = 'D:/jdk-17'
$work = 'D:/ga-audio-01'
$adb = Join-Path $env:ANDROID_HOME 'platform-tools/adb.exe'
python -IB tools/relink/build.py "$work/native" --jobs 2
if ($LASTEXITCODE) { throw 'Native build failed' }
python -IB tools/relink/pack.py "$work/native" "$work/apk"
if ($LASTEXITCODE) { throw 'Packaging failed' }
Get-Content "$work/apk/apk.json"
& $adb devices -l
```

## 诊断版的安装、运行与复原

1. `build.py` 从与脚本相同的源码树复制实际适配器、ABI 和核心至空工作目录，验证输入摘要。每个核心从头构建一次，再仅重编受影响的对象并重新链接两次。替换版给 `blip_read_samples` 加入原子调用计数，melonDS 的临时导出表增加查询符号。没有改写采样。补丁、构建日志、符号表、ELF 段、源码和对象均保存在各核心的三个阶段目录中。复原源码、对象和共享库必须分别与基准逐字节相同。脚本不会修改原始源码树。
2. `pack.py` 用项目的自制音调程序生成两个测试输入。它打包同一套诊断前端和实际 arm64 适配器，生成随机专用包名和一次性本地测试证书，用同一证书签四套 APK。证书私钥随临时目录清理，保留四套已签名文件用于恢复。诊断应用允许调试，仅将运行指标写入自身数据目录，便于 ADB 读取。它不请求存储或网络权限，不加载用户游戏。不要将诊断 APK 用作发行包。
3. 在有权使用的 arm64 测试设备上确认可以暂停其他工作，选择安全的媒体音量，解锁屏幕，允许自己的电脑调试。运行命令后会播放四组短音。若设备要求手动确认安装，先核对随机诊断包身份。遇到系统安全拦截时停止并查明原因。脚本不会关闭系统保护或更改全局设置。

```powershell
$device = Read-Host '输入 adb devices 中的测试设备序列号'
python -IB tools/relink/run.py "$work/apk" $device "$work/result"
if ($LASTEXITCODE) { throw 'Check device.json before recovery' }
Get-Content "$work/result/device.json"
```

首次安装前必须确认该随机包名没有安装记录。脚本按原版、仅替换 mGBA、仅替换 melonDS、双核复原的顺序安装。每次都核对设备内 APK 摘要。每个核心通过 ABI v2 加载测试文件，运行 90 帧，核对非静音立体声 PCM 和 Android AudioTrack 播放头。只有当前替换的核心应有正计数。其余核心的 -1 表示没有导出计数器。四轮同一核心的 PCM 摘要必须完全一致。电池达到 50 °C、系统温控达到 3 级、读不到温控或发生异常时停止。只停止本次启动的独立包，不卸载或清数据。

若在替换阶段中断，请先排除设备异常，待温控正常且设备可用后运行下列恢复命令。它仅接受与本批次记录匹配的已安装诊断包。指定新的报告路径，保留原始失败记录。

```powershell
python -IB tools/relink/run.py "$work/apk" $device "$work/recovery" --restore-only
```

`native/native.json` 提供两套库每阶段的摘要。`apk/apk.json` 记录包名、证书和文件摘要。`result/device.json` 中的 `verified_restore` 表示诊断包恢复验证。音轨完成仅证明播放接口消费了数据，不能证明设备未静音或扬声器听感。

## 重建完整应用

在另一个干净源码副本内修改上表对应的 C 文件，必要时同步其头文件。无需给自己的实现添加诊断计数器，也无需使用诊断脚本或改动脚本中的基准摘要。两个核心的 `cores/<核心>/src/main/cpp/CMakeLists.txt` 已包含相应的 C 文件。若需要新增源文件，在相应 CMake 目标中加入它们。保留完整清洁副本和自己的修改补丁，便于恢复。若想复用本次示例修改，可将任一 `native/<核心>/counted/blip_buf.c` 复制至该副本对应路径。普通前端不使用计数 API。

请按根目录 README.md 与[模型说明](../translation/README.md)准备 SDK 及模型。以下使用未签名的 playProduction 变体。将 $work 指向源码目录以外的个人工作目录，密钥由本人保管。仅在未安装同包名应用的独立设备使用。

在源码根目录执行。使用新的外部工作目录，并确保未设置他人的签名配置。该变体使用正式包名 `com.gooseyarc.emulator`，请选用未安装相同包名的隔离测试环境。

```powershell
if (Test-Path -LiteralPath 'release-config/local-signing.properties') { throw 'Use a fresh source copy' }
if (-not $env:GOOSEYARC_TRANSLATION_DIR) { throw 'Prepare translation assets first' }
python -IB tools/translation/verify_assets.py $env:GOOSEYARC_TRANSLATION_DIR
if ($LASTEXITCODE) { throw 'Check translation inputs' }
.\gradlew.bat "-Pkotlin.project.persistent.dir=$($PWD.Path)/../ga-kotlin" :app:assembleWebProduction
if ($LASTEXITCODE) { throw 'Build failed' }
$unsigned = 'app/build/outputs/apk/play/production/app-play-production-unsigned.apk'
$bt = Join-Path $env:ANDROID_HOME 'build-tools/36.0.0'
$key = Join-Path $work 'personal-test.p12'
$apk = Join-Path $work 'personal-test.apk'
if (-not (Test-Path -LiteralPath $key)) {
  & "$env:JAVA_HOME/bin/keytool.exe" -genkeypair -keystore $key -storetype PKCS12 -alias local -keyalg RSA -keysize 3072 -validity 3650 -dname 'CN=Personal test'
  if ($LASTEXITCODE) { throw 'Local key creation failed' }
}
& "$bt/apksigner.bat" sign --ks $key --ks-key-alias local --out $apk $unsigned
if ($LASTEXITCODE) { throw 'Local signing failed' }
& "$bt/apksigner.bat" verify --print-certs $apk
if ($LASTEXITCODE) { throw 'Signature check failed' }
& "$bt/aapt2.exe" dump badging $apk | Select-String '^package:'
```

核对输出包名和个人测试证书后，选用未安装该包名的独立测试环境。只对自己的测试包使用下列命令。

```powershell
& $adb -s $device install $apk
```

从桌面打开测试应用，使用独立数据目录和有权使用的游戏检查音频。保留本地密钥和未跟踪的签名配置，不随源码公开。需要恢复时，在相同副本中从保存的清洁副本还原改动文件，保持相同测试包名与签名，重新构建、再次核验签名和包名，最后仅对自己安装的测试包运行 `adb -s <设备> install -r <恢复版APK>`。签名冲突时停止。不要覆盖正式应用、卸载已有包或清除存档。
