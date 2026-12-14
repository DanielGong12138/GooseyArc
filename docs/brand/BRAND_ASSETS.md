# GooseyArc · Brand sources / 品牌源文件

Copyright © 2026 Little Goosey. GPL-3.0-only applies to the original project work within the rights held, including permission to modify and redistribute. No trademark licence or official endorsement is implied. See [GPL v3](../../LICENSE) and [third-party notices](../../THIRD_PARTY_NOTICES.md).

## Inputs / 输入

- [GA-A-008](../reference/brand-original/OWNER-BRAND-REF-01.png) is the owner's original ChatGPT-generated 960 × 640 PNG. The owner authorised its commercial use, modification and source redistribution within the rights held. No earlier layered source file was found. SHA-256 `9409e49a522669723110054c9f5f3fd14de340b63e523d4c576b08c43a3ad50c`.
- GA-A-009 uses the traced head, newly outlined text and a generated background. Edit [SVG](../../brand/svg), [Android vectors](../../brand/android) and [generator](../../tools/brand/build_brand.py). Android builds consume the checked-in app and design-system resources. They do not require the separate font file, image tools or a ChatGPT account.
- The letters use Noto Sans SC at weight 900. Copyright 2014–2021 Adobe, with Reserved Font Name “Source”. [SIL Open Font License 1.1](../../licenses/OFL-1.1-NotoSansSC.txt). Obtain the [pinned public input](https://raw.githubusercontent.com/google/fonts/2894aab31764f10f29c421bdfd2340d3b382d384/ofl/notosanssc/NotoSansSC%5Bwght%5D.ttf) and its [upstream terms](https://raw.githubusercontent.com/google/fonts/2894aab31764f10f29c421bdfd2340d3b382d384/ofl/notosanssc/OFL.txt). This font is not bundled. It differs from the original font recorded in [build-report.json](../../brand/build-report.json). Its advances and outlines match for all eight distinct letters. The rebuilt report records the new font filename and digest.

## Rebuild / 重新生成

Run from a disposable copy of the source root because the generator overwrites the derived assets. The example assumes Python 3.8, Pillow 10.4, NumPy 1.24.4, OpenCV 4.10 and fontTools 4.57. The original PNG stays unchanged. Save the downloaded font outside the repository.

```python
# Run this Python snippet from the source root.
from hashlib import sha256
from pathlib import Path
from subprocess import run
from tempfile import TemporaryDirectory
from urllib.request import urlopen
import sys

url = "https://raw.githubusercontent.com/google/fonts/2894aab31764f10f29c421bdfd2340d3b382d384/ofl/notosanssc/NotoSansSC%5Bwght%5D.ttf"
with TemporaryDirectory() as tmp:
    with urlopen(url, timeout=60) as resp:
        body = resp.read(18000000)
    if sha256(body).hexdigest() != "a3041811a78c361b1de50f953c805e0244951c21c5bd412f7232ef0d899af0da":
        raise ValueError("Font SHA-256 mismatch")
    font = Path(tmp) / "notosanssc.ttf"
    font.write_bytes(body)
    run([sys.executable, "-B", "tools/brand/build_brand.py", str(Path.cwd()), str(font)], check=True)
```

`tools/brand/make_brand_sheets.py` creates an optional review sheet. System fonts can change its labels. No proprietary system font is included or required for the application. Local comparison images in `docs/reference/comparisons` are not product assets.

原始输入为负责人使用个人 ChatGPT 生成并授权随源码公开的 PNG，未发现更早的分层文件。鹅头经描摹，字标以 Noto Sans SC 900 字重重新生成。可直接编辑 SVG、XML 及脚本。应用构建使用现成矢量，无须另装字体。重绘时请在独立副本的根目录运行上面的代码。固定公开字体与原字体的文件摘要不同，八个不同字符的轮廓和字宽一致。生成报告中的字体名称及摘要因此变化。预览表可能因系统字体不同而变化。项目按实际享有的权利以 GPL-3.0-only 提供，不代表商标授权或官方背书。
