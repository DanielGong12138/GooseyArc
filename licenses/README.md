# licenses/ · 许可证原文索引

本目录保存各构建变体使用的许可证原文。双核候选按实际组件清单选取正文，复制到 APK 的 `assets/notices/licenses/`，
由两个应用内页面读取：关于 → 第三方开源许可（`compliance/dependencies.json`）和 设置 → 应用 → 开源许可证（`compliance/components.json`）。
每个文件被哪些组件引用，以 `compliance/components.json` 的 `licenseFiles` 为准；`tools/check_licenses.py` 检查引用的文件是否存在，
并要求使用“经核实的 LicenseRef”（`tools/compliance_lib.py` 的 `VERIFIED_LICENSEREFS`）的组件附上对应原文。
2026-12-14 已核对目录中 18 份许可正文的 SHA-256。双核候选的选择逻辑见 `tools/candidate.py`。实际编入的组件按同版清单和构建结果核实。

| 文件 | SPDX / LicenseRef | 使用者（组件 id） | 来源 | SHA-256 | 备注 |
|---|---|---|---|---|---|
| `GPL-3.0.txt`（与根目录 `LICENSE` 逐字节相同） | GPL-3.0-only / GPL-3.0-or-later | gooseyarc、mockcore、ui-icons、brand-artwork、dex-fictional-data、test-evidence、project-docs、mgba-adapter、core-melonds、melonds-sha1、melonds-adapter | gnu.org `gpl-3.0.txt`（git blob `f288702d2fa16d3cdf0035b15a9fcbc552cd88e7`；取自 NooDS 官方仓库的 `git show HEAD:LICENSE`，并与 2026-12-12 从 https://www.gnu.org/licenses/gpl-3.0.txt 取得的文件逐字节比对一致） | `3972dc9744f6499f0f9b2dbf76696f2ae7ad8af9b23dde66d6af86c9dfb36986` | **D-133 替换**：原来是 SPDX 版文本（`fb981668…`，排版不同、正文相同），O-08 关闭 |
| `Apache-2.0.txt` | Apache-2.0 | androidx、kotlin-stdlib、kotlinx-coroutines、kotlinx-serialization、okio、jspecify、jetbrains-annotations、guava-listenablefuture、gradle-wrapper、构建工具 | apache.org `LICENSE-2.0.txt` | `cfc7749b96f63bd31c3c42b5c471bf756814053e847c10f3eb003417bc523d30` | 2026-12-12 复核：打包的 139 个 Maven 构件中没有 NOTICE 文件（`compliance/artifact-notice-scan.txt` 重新生成后逐字节不变） |
| `Apache-2.0-WITH-LLVM-exception.txt` | Apache-2.0 WITH LLVM-exception | llvm-libcxx | llvm-project `libcxx/LICENSE.TXT` | `539dd7aed86e8a4f12cbdd0e6c50c189c7d74847e4fecc64ce2c6ee3a01da38b` | 与 NDK r28c `toolchains/llvm/prebuilt/windows-x86_64/NOTICE` 第 593–903 行（libc++ 段）逐字节相同 |
| `LLVM-runtimes-NOTICE-NDK-r28c.txt` | Apache-2.0 WITH LLVM-exception（含旧版 NCSA / MIT 声明） | llvm-libcxx | NDK r28c 上述 NOTICE 第 1–1216 行原样摘录（LLVM 总声明、compiler-rt、libc++、libc++abi） | `d59415464fc97171bfac168f322a287d41afde0531111eaf0d7ee265a02ce5ab` | **D-133 新增**：静态链接的 libc++abi、展开库与 compiler-rt 内建函数的声明（NOTICE 全文 SHA-256 `f96f763beb66a7ba7a667647fc64c0226ace875e590c831fdd9579ec1c1d91e1`） |
| `BSD-3-Clause-protobuf.txt` | BSD-3-Clause | protobuf-lite-androidx | protobuf 上游 LICENSE（前两行为本项目说明） | `3743401210c8825bd8ab9d6765626ca35490d1a5331744147f9d2a0b1df22339` | D-133：AndroidX 重新打包的是 protobuf 4.28.2（`RuntimeVersion` 常量）；第 4–35 行与上游 `v28.2/LICENSE` 逐字相同 |
| `OFL-1.1-NotoSansSC.txt` | OFL-1.1 | wordmark-noto-sans-sc | [Noto Sans CJK Sans2.004](https://github.com/notofonts/noto-cjk/tree/523d033d6cb47f4a80c58a35753646f5c3608a78) 的 LICENSE，保留字标用途说明与版权行 | `9888e8b8f93be9733cf520dae3d5671a58cf93c9b1d0357e813c647951a4ef98` | 仅使用字重 900 的矢量轮廓，原生成输入见 `brand/build-report.json` |
| `MIT-M2M100.txt` | MIT | m2m100-418m | Facebook, Inc. and its affiliates，模型及词表来源见 `tools/translation/model-origin.json` | `52412d7bc7ce4157ea628bbaacb8829e0a9cb3c58f57f99176126bc8cf2bfc85` | 独立权重下载一并提供署名、许可和摘要 |
| `MIT-Braille.txt` | MIT | braille-ml-v2 | Wicus van der Linden，来源见 `tools/translation/braille-origin.json` | `767ec7249b23b3049ae67bd5ce72ac101438de1362e8734e566cac99525e477f` | 仅模型及必要资源，不含训练数据 |
| `MPL-2.0.txt` | MPL-2.0 | core-mgba、mgba-hash-crc32 | mGBA 0.10.5 `LICENSE` | `fab3dd6bdab226f1c08630b1dd917e11fcb4ec5e1e020e2c16f83a0a13863e85` | 仅内部构建（D-078） |
| `LGPL-2.1.txt` | LGPL-2.1-or-later | mgba-blip-buf、melonds-blip-buf | blip_buf 附带的 `license.txt`（mGBA 与 melonDS 两份措辞相同） | `5df07007198989c622f5d41de8d703e7bef3d0e79d62e24332ee739a452af62a` | 仅内部构建 |
| `BSD-3-Clause-inih.txt` | BSD-3-Clause | mgba-inih | mGBA `src/third-party/inih/LICENSE.txt` | `9ae3b39e83e9158e44b67733baa3bb2d84e80efdcfb14a5820210a42c7abdf7f` | 仅内部构建 |
| `Gary-Brown-CRC32.txt` | LicenseRef-Gary-Brown-CRC32 | mgba-hash-crc32 | mGBA `src/util/crc32.c` 第 2–3、40 行原样引用 | `9217b2ec72db8d964ed5d422dd1ab768156bfa9dc92dd9f7df8dbbb982c49451` | **D-133 新增**（原来被 REUSE.toml 整体标为 MPL-2.0，属错误分类） |
| `PublicDomain-declarations.txt` | LicenseRef-PublicDomain | mgba-hash-crc32、melonds-sha1 | 原样引用：melonDS `src/sha1/sha1.c`/`sha1.h`，mGBA `src/util/hash.c`、`include/mgba-util/platform/windows/getopt.h` | `c0ab0080b7c61c4ca7351d4af7fef1d804529c42727297d9454df705f0adba60` | **D-133 新增**；公有领域声明在部分法域的效力待律师确认 |
| `BSD-2-Clause-FreeBIOS.txt` | BSD-2-Clause | melonds-freebios | melonDS 1.1 `freebios/drastic_bios_readme.txt`（整文件） | `ae30cfa598415a01657dcc7c49d639eb76ab1cf175f2de85457e49d26d25865a` | **D-133 新增**；与 `third_party/melonds/UPSTREAM.sha256` 一致 |
| `FatFs-ChaN.txt` | LicenseRef-FatFs | melonds-fatfs | melonDS 1.1 `src/fatfs/LICENSE.txt` | `b896e32fb2cdb3fc8b3b6fd854706fca4ac55619fbb6d5eb2429cb05ee338966` | **D-133 新增**；与 UPSTREAM.sha256 一致 |
| `MIT-teakra.txt` | MIT | melonds-teakra | melonDS 1.1 `src/teakra/LICENSE` | `84ac887a2ae105eacfb5aeb1921502ef91e0bd230bb2e6de3e8507f79177adf5` | **D-133 新增**；与 UPSTREAM.sha256 一致 |
| `Unlicense-tiny-AES-c.txt` | Unlicense | melonds-tiny-aes-c | melonDS 1.1 `src/tiny-AES-c/unlicense.txt` | `7e12e5df4bae12cb21581ba157ced20e1986a0508dd10d0e8a4ab9a4cf94e85c` | **D-133 新增**；与 UPSTREAM.sha256 一致 |
| `BSD-2-Clause-xxhash.txt` | BSD-2-Clause | melonds-xxhash | melonDS 1.1 `src/xxhash/xxhash.h` 第 1–34 行原样摘录 | `c1ac3dce03d7380e184f29bec10aae9e7dd3bad080544b8ac6dacfcbba0d0f5b` | **D-133 新增** |

## melonDS 1.1 所含组件的来源

- [tiny-AES-c](https://github.com/kokke/tiny-AES-c/tree/ca85e00de963102d3999ea5fa865c0deff6370d3) 的 `aes.c`、`aes.h`、`aes.hpp`、README 及 Unlicense 文本均与引入的文件逐字节一致。
- [Teakra](https://github.com/wwylele/teakra/tree/01db7cdd00aabcce559a8dddce8798dabb71949b) 的目录许可为 MIT。随本源码提供的 63 件中，39 件与上述版本一致，24 件后经 melonDS 修改。[修改范围](https://github.com/melonDS-emu/melonDS/compare/4cc34121b0db2cf77541014271af8d79fed35f26...b86390e4428bf38ce4c1ce0e9ca446d6d25955e8)限查 `src/teakra/`。保留 MIT 原文、melonDS 的 GPL 及对应源码。
- `sha1.c`、`sha1.h` 保留 Steve Reid 的原始声明。[C++ 包装头](https://github.com/melonDS-emu/melonDS/blob/235da420c8ac0bcec5a21db6f3cce4ae190fb7c5/src/sha1/sha1.hpp) 来自 melonDS，按父项目许可处理。

## 不需要放在本目录的许可证

| 许可证 | 组件 | 原因 |
|---|---|---|
| GPL-2.0-only WITH Classpath-exception-2.0 | Temurin JDK 17.0.21.1+2 | 只用于构建，不分发 |
| EPL-1.0、BSD-3-Clause（Hamcrest） | JUnit 4.13.2、Hamcrest 1.3 | 只用于测试，不进入任何分发包（release APK 的 dex 中没有 `org/junit`、`org/hamcrest`） |
| PSF-2.0、MIT、BSD-3-Clause、Apache-2.0、HPND | Python 3.8.9 及品牌脚本用的 fontTools、numpy、opencv-python-headless、Pillow | 只运行 `tools/*.py` |
| Android SDK License | SDK / build-tools / NDK 工具 | 工具使用条款；NDK 中被链接进应用的 LLVM 运行库已单独列出 |

候选核心（SameBoy MIT、NooDS GPL-3.0-or-later）尚未接入，许可证原文在接入审计通过时再加入。
