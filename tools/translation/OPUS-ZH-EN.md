# 中译英离线包 / Chinese to English offline pack

本目录只放准备工具和来源记录。语言包是独立的可选模型数据，当前仅在本地验收。
运行时无需读取原始 PyTorch 文件。原英译中包及其 Apache 许可记录保持独立。

This optional data pack is for local review. It is separate from the application and
from the English to Chinese pack. No release, publication or device performance claim
is made here.

## 来源和使用条件

2026-12-16 工程复核 · Codex

- 原作者为赫尔辛基大学语言技术研究组，原模型为
  [Helsinki-NLP/opus-mt-zh-en](https://huggingface.co/Helsinki-NLP/opus-mt-zh-en/tree/cf109095479db38d6df799875e34039d4938aaa6)。
  [固定版本的模型卡](https://huggingface.co/Helsinki-NLP/opus-mt-zh-en/blob/cf109095479db38d6df799875e34039d4938aaa6/README.md)
  声明 CC BY 4.0。六项输入的原始链接、Git 对象标识、文件长度及 SHA-256 均在
  [来源登记](opus-zh-en-origin.json) 内。
- [CC BY 4.0 原文](https://creativecommons.org/licenses/by/4.0/legalcode.en)
  第 2、3 节允许在履行条件后复制、修改和分享，包括商业用途。保留作者署名、
  来源、许可、免责说明和修改记录，避免暗示原作者认可，勿对受许可材料另加
  限制或施加妨碍许可权利的技术措施。上游模型卡的引用、偏见警示和说明随包原样保留。
- Little Goosey 量化矩阵、合并相同数据表并导出分词数据，未重新训练。
  [中英文声明](OPUS-ZH-EN-NOTICE.txt) 和 [许可全文](CC-BY-4.0.txt) 随包提供。
  转换成果同样按 CC BY 4.0 提供。工具保留 GPL-3.0-only。该包只含模型数据和
  说明，不含执行引擎、Python、NumPy、游戏、固件或训练语料。开发工具依赖无需随包分发。
- 如对外提供，应持续保留包内声明，在下载入口和应用内提供可查阅的来源及许可，
  同步项目依赖、第三方声明和版本登记。本次仅记录包内材料和技术核验，
  未批准正式分发。模型卡不构成对第三方商标、隐私或所有训练文本的独立授权。

## 离线复现 / Offline reproduction

Use the six exact files named under `inputs` in [the manifest](opus-zh-en-origin.json).
Keep the source outside the checkout. Set `OPUS_ZH_EN_SOURCE` to its directory and
`OPUS_ZH_EN_OUTPUT` to a new directory outside the checkout. Run from the repository
root in PowerShell. The reference conversion used CPython 3.8.9 and NumPy 1.24.4.
The converter checks the checkpoint before scanning its fixed index as literal
tokens. It does not unpickle objects, execute model code or fetch remote assets.

```powershell
$src = $env:OPUS_ZH_EN_SOURCE
$out = $env:OPUS_ZH_EN_OUTPUT
python -IB tools/translation/build_chinese_pack.py build "$src" "$out"
python -IB tools/translation/check_chinese_pack.py "$src" "$out/GooseyArc-zh-en.zip"
python -IB tools/translation/build_chinese_pack.py verify "$out/GooseyArc-zh-en.zip"
```

For a repeat assembly, append `--exports GAM_DIR` to the build command and choose a
fresh destination. That path needs the unchanged model card and both pinned GAMs
only. The two checks and assembly from existing GAMs use the Python standard library.
Run with `-IB` to avoid loading code from the current working directory or writing
bytecode. Do not commit weights, generated token tables or the ZIP.

## 运行时约定 / Runtime contract

The model translates Chinese into English only. Do not prepend the en-zh target
language token. ID 5 means a full stop in this dictionary. EOS is 0, unknown is 1
and the decoder starts at PAD 65000. The uncompressed archive entries have fixed
physical data offsets for direct mapping.

| Entry | Offset | Bytes |
| --- | ---: | ---: |
| translation/zh-en/weights-opus.gam | 64 | 79585600 |
| translation/zh-en/tokens.gam | 79585722 | 1124769 |
| NOTICE.txt | 80710531 | 1850 |
| LICENSE.txt | 80712422 | 18657 |
| MODEL-CARD.md | 80731122 | 3174 |

`GooseyArc-zh-en.zip` is 80734644 bytes. Its SHA-256 is
`53df2f121712e24a6a0a9b20a2a129b014b16ed1b13f1ed4c9cf1fa286bd28d3`.
