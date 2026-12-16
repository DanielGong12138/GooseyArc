# binjnes · FC / NES 对应源码

2026-12-15 核对上游文件，2026-12-16 复核本地修改并把以下六个文件与 FC 适配层纳入官网和 Google Play 构建配置。发行前仍须单独核对实际产物与同版源码。

## 来源和完整性

- 官方仓库 [binji/binjnes](https://github.com/binji/binjnes)，固定提交 [e2f5871a28ff189daa82b70be9324a42e2aaf9fd](https://github.com/binji/binjnes/tree/e2f5871a28ff189daa82b70be9324a42e2aaf9fd)，适配器报告的短版本号为 `e2f5871a28ff`。
- 从 `https://raw.githubusercontent.com/binji/binjnes/e2f5871a28ff189daa82b70be9324a42e2aaf9fd/` 逐个读取 [UPSTREAM.sha256](UPSTREAM.sha256) 中的路径。逐文件按 Git blob 规则计算 SHA-1，与该提交的 [Git 树](https://api.github.com/repos/binji/binjnes/git/trees/e2f5871a28ff189daa82b70be9324a42e2aaf9fd?recursive=1) 核对。原文件和实际使用的源码分别以 SHA-256 固定。
- 在本目录运行 `sha256sum -c SHA256SUMS` 校验当前许可和源码。在独立的原始上游目录使用 `UPSTREAM.sha256` 校验原文件。两份清单的差异见 [CHANGES.md](CHANGES.md)。
- [上游 LICENSE](https://github.com/binji/binjnes/blob/e2f5871a28ff189daa82b70be9324a42e2aaf9fd/LICENSE) 已按原始字节保存在 [LICENSE](LICENSE)，SHA-256 为 `85a646746fecd24ea3dcfdfe814a614419826a2119048e69f09b5c62a6b1e420`。

## 许可和分发条件

已检查文件头及外部引用。`common.h` 署名 Ben Smith 2017，`memory.h` 署名 Ben Smith 2018，`cartdb.h`、`emulator.c`、`emulator.h`、`vec.h` 署名 Ben Smith 2021，均明确指定 MIT。四份修改文件保留原注释并标明修改日期和主体。本目录的修改沿用 MIT。

[MIT](https://spdx.org/licenses/MIT.html) 允许修改、分发和商业销售。任何包含本组件或实质部分的副本须附带原始版权及许可声明，保留完整免责声明，并同时保留各源文件原始署名。MIT 的声明保留条件与 [GPLv3 第 7 条](https://opensource.org/license/gpl-3.0) 允许保留的法律声明相容。`cores/fc` 中的 GooseyArc 适配器、构建脚本及自制测试为 GPL-3.0-only。若以后分发组合程序，应提供其完整同版对应源码、修改记录、构建与安装所需材料、GPL 全文及适用的第三方声明，确保用户可取得这些内容。此内部记录不代替实际分发核验。

## 依赖和排除范围

唯一上游编译单元为 `src/emulator.c`。其五个本地头文件均在本目录，`cartdb.h` 仅保留系统和镜像枚举。Android 侧使用 NDK 的 C 运行时、数学库及编译器内建向量操作，无额外第三方链接或下载依赖。适配器使用本项目的 `ga_core.h` 和 `ga_rom_fd.h`。

支持 iNES 和 NES 2.0 的部分 NTSC、PAL 板型，覆盖映射器 0–4、7、11、66、71、94、180，具体容量与排除项见 [CHANGES.md](CHANGES.md)。映射器 1–4 取自同一固定提交的 [emulator.c](https://github.com/binji/binjnes/blob/e2f5871a28ff189daa82b70be9324a42e2aaf9fd/src/emulator.c#L2176-L2681)，重新核对上游文件 SHA-256 后裁剪。继续排除上游子模块、前端、网站、游戏、测试 ROM、卡带数据库、资源包、工具、BIOS、固件及密钥。上游附带外部来源的色板与位运算查表没有进入本目录。CPU、PPU 时序和 APU 滤波等实现表属于带 MIT 文件头的模拟器代码。测试在内存中自行构造卡带数据，无需商业游戏或外部文件。
