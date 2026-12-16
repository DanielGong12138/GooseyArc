# binjnes 修改记录

2026-12-15，Little Goosey 内部 FC 验证。修改作者为 Little Goosey 项目贡献者，使用 Codex 辅助。基线和逐文件哈希见 [ORIGIN.md](ORIGIN.md)。本目录改动采用 MIT。

- `LICENSE`、`src/common.h` 和 `src/memory.h` 保留上游原始字节。
- `src/cartdb.h` 仅保留镜像类型和制式定义，移除子映射号、数据库描述与查询入口。
- `src/vec.h` 去掉 ARMv7 不支持且未使用的 128 位整数字段。尾零计数只用编译器内建函数，移除引用外部资料的备用实现。
- `src/emulator.h` 移除未使用的 MMC3 缓存、帧颜色转换、文件与即时存档等接口。
- `src/emulator.c` 移除下表以外的映射器实现、数据库和 NES 2.0 解析、外部色板、反汇编、文件和即时存档读写、随机内存初始化。仅接受长度精确的 NTSC iNES 1.0，拒绝 trainer、四屏镜像、非零扩展标志或多组 PRG RAM。仅当电池位置位时向宿主提供原始 8 KiB 存档。
- `src/emulator.c` 用逐位算法替换上游带外部出处的反转及交织表，修正移位类型和行号索引。对齐机器对象，处理分配失败并释放音频缓存。检查 PPU、CPU 和音视频输出边界，将致命错误传给宿主。补齐复位步骤 125 和 126 对应的 DMC 读取停顿值。
- [适配器](../../cores/fc/src/main/cpp/fc_core.c) 自行按 YIQ 近似生成调色板、转换音视频、映射单人手柄并管理电池存档。原始状态结构体含未经验证的执行索引，本次不支持其外部导入。适配器与[自制测试](../../cores/fc/src/test/cpp/fc_nrom_test.c) 独立于本目录，按 GPL-3.0-only 提供。

## 2026-12-15 开发构建的板型扩展

ROM 容量须为二次幂。下表的 RAM 代表 CHR 数量为零时提供的 8 KiB 可写区。

| iNES 映射器 | PRG ROM (KiB) | CHR ROM (KiB) 或 RAM |
| --- | --- | --- |
| 0 NROM | 16、32 | 8 或 RAM |
| 1 MMC1 | 32–256 | 8–128 或 RAM |
| 2 UxROM | 32–256 | 仅 RAM |
| 3 CNROM | 16、32 | 8–32 |
| 4 MMC3 | 32–512 | 8–256 或 RAM |

复用上游寄存器与换页逻辑。MMC1 按 CPU 分频处理相邻写入，重置串口时恢复末页固定模式。MMC3 保留常规 A12 低电平过滤与计数，启用中断时每个 CPU 周期同步实际 PPU 取数，不引入上游中断预测表。iNES 1.0 无法区分所有板型变体，未模拟 UxROM/CNROM 总线冲突、MMC1 额外 PRG 地址线、MMC6 或特殊 IRQ 变体。

[自制换页测试](../../cores/fc/src/test/cpp/fc_banks_test.c) 以 GPL-3.0-only 提供。执行生成的 6502 程序，通过 SRAM 读取 CPU/PPU 换页结果，验证 MMC3 中断开关、镜像、写保护、存档回载和拒绝错误卡带后保留原档。该测试没有覆盖所有游戏或逐周期硬件一致性。

## 2026-12-16 FC 主机接入

Little Goosey 项目贡献者使用 Codex 辅助修改 `src/emulator.c` 和 `src/emulator.h`。这两个文件保留 Ben Smith 的版权声明和 MIT 许可证。其余上游文件沿用前次记录。

- 增加限于下列板型及原有 0–4 号板型的 [NES 2.0](https://www.nesdev.org/wiki/NES_2.0) 头解析，包括可表示的二次幂指数编码、512 字节 trainer、MMC3 四屏镜像、NTSC 和 PAL。双制式采用 NTSC。CPU 取数触发新帧时及时返回，避免 PAL 帧越过音频缓冲边界。
- 增加离散逻辑换页，2、3、7 号识别 NES 2.0 子板 1 和 2，其中 2 模拟总线冲突。其他板型仅接受子板 0。未声明子板的 iNES 仍使用无总线冲突模式。未提供特殊板型、额外外设和数据库推断。
- 增加 ROM 读过滤回调和帧边界状态恢复接口，先校验时序、执行位置、布尔值及映射状态，再恢复寄存器和工作内存并重建映射指针。宿主回调、指针、卡带和金手指设置不从存档读入。

| 新增映射器 | PRG ROM (KiB) | CHR ROM (KiB) 或 RAM |
| --- | --- | --- |
| 7 AxROM | 32–256 | 仅 RAM |
| 11 Color Dreams | 32–128 | 8–128 |
| 66 GxROM | 32–128 | 8–32 |
| 71 Camerica | 32–256 | 仅 RAM |
| 94 UN1ROM | 32–128 | 仅 RAM |
| 180 UNROM-180 | 32–128 | 仅 RAM |

NES 2.0 可指定无 PRG RAM 或单组 8 KiB 易失或电池供电的 PRG RAM。无 CHR ROM 时需声明 8 KiB CHR RAM。trainer 载入地址为 `$7000`，已有电池保存数据优先。ROM 容量仍须为二次幂。仅支持普通双手柄主机，未支持额外 ROM 区、混合 RAM、MMC6 和特殊 IRQ 变体。

以下文件位于本目录之外，由 Little Goosey 以 GPL-3.0-only 提供。

- [FC 适配器](../../cores/fc/src/main/cpp/fc_core.c) 提供双手柄、帧率切换、SRAM 和工作内存读取。[即时存档](../../cores/fc/src/main/cpp/fc_snapshot.inc) 包含程序和图形状态、当前帧及音频滤波历史，带版本、卡带及数据 CRC，供宿主多槽存档与回溯使用。
- [金手指](../../cores/fc/src/main/cpp/fc_cheats.inc) 根据 [Game Genie 编码说明](https://tuxnes.sourceforge.net/gamegenie.html) 独立实现 6/8 字符解码，支持 RAW CPU RAM、PRG RAM 和 PRG ROM。ROM 补丁在当前映射中读取时应用，保留原始文件。
- [自制增量测试](../../cores/fc/src/test/cpp/fc_next_test.c) 生成的 6502 程序、字形和图像均为原创测试素材。可将测试链接到 `libga_fc.so` 并使用 `--capture` 输出 Skyline.nes 和两个真实 RGBA 帧缓冲文件。测试 ROM 不打包进应用。

## 2026-12-16 双手柄读取和 71.1 子板

Little Goosey 项目贡献者使用 Codex 辅助修改 `src/emulator.c`，保留 Ben Smith 的版权声明，修改沿用 MIT。

- 修正两个[标准手柄](https://www.nesdev.org/wiki/Standard_controller)的串行读取。向 `$4016` 连续写入低电平时保留两个端口各自的读取进度，避免游戏切换扩展输出位时再次读到 A 键。
- 新增 [NES 2.0 子板 71.1](https://www.nesdev.org/wiki/NES_2.0_submappers) 的 BF9097 [单屏镜像及换页寄存器](https://www.nesdev.org/wiki/INES_Mapper_071)。要求 32、64 或 128 KiB PRG ROM、8 KiB CHR RAM，无 PRG RAM。启动时选择第 0 页，写入 `$8000–$9FFF` 的第 4 位切换显示页。iNES 及显式 71.0 继续使用头部指定的固定镜像，不按游戏名推断板型。
- [自制端口测试](../../cores/fc/src/test/cpp/fc_ports_test.c) 位于核心目录外，采用 GPL-3.0-only。通过模拟 CPU 读取手柄和图形内存，核对双端口串行数据、71.0 与 71.1 的显示页、PRG 换页和错误配置拒绝。只在内存中生成程序，不附带商业 ROM。

## 2026-12-16 Color Dreams 子板 11.1 与 11.2

Little Goosey 项目贡献者使用 Codex 辅助修改 `src/emulator.c` 的头部判断，保留 Ben Smith 的版权声明，修改沿用 MIT。原始哈希保留在 `UPSTREAM.sha256`，修改后哈希见 `SHA256SUMS`。

依据 [NES 2.0 子板定义](https://www.nesdev.org/wiki/Submapper) 及 [Mapper 11 寄存器说明](https://www.nesdev.org/wiki/INES_Mapper_011)，补齐游戏库和核心加载时对 11.1 与 11.2 的识别。沿用现有写入逻辑，11.1 直接使用写入值，11.2 将写入值和当前映射的 ROM 字节按位与后换页。原 iNES 与 11.0 保持既有行为。未放宽容量、文件长度或其他子板限制。

[自制测试](../../cores/fc/src/test/cpp/fc_m11_test.c) 采用 GPL-3.0-only，在内存中生成不带 PRG RAM 的 6502 样本，核对两种总线行为、PRG 和 CHR 页、即时存档恢复及错误文件拒绝。

## 2026-12-16 MMC1 固定程序区子板 1.5

Little Goosey 项目贡献者使用 Codex 辅助修改 `src/emulator.c` 的卡带识别和 PRG 地址映射，保留 Ben Smith 版权声明，修改沿用 MIT。修改后哈希见 `SHA256SUMS`。

按 [NES 2.0 子板定义](https://www.nesdev.org/wiki/Submapper)和 [MMC1 寄存器说明](https://www.nesdev.org/wiki/INES_Mapper_001)，游戏库与核心接受明确指定 1.5 的 32 KiB 固定 PRG ROM、8–128 KiB 二次幂 CHR ROM、无 PRG RAM 卡带。CPU 直接选择程序页，MMC1 写入仍可切换 CHR。iNES 和 1.0 保留原有程序换页行为。未将此子板用于推测其他 32 KiB 卡带的接线。

[GPL-3.0-only 自制测试](../../cores/fc/src/test/cpp/fc_mmc1_fixed_test.c) 在内存生成 6502 程序，分别验证常规及指数编码、两种 PRG 模式、移位寄存器复位、CHR 切换、重新载入后恢复即时存档及无效组合拒绝。
