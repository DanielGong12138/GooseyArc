# melonDS — upstream source record (corresponding source)

> GooseyArc integration record. For the patch, affected files and dates, see `GOOSEYARC_MODIFICATIONS.md`.

| Item | Value |
|---|---|
| Project | melonDS (Nintendo DS emulator) |
| Official repository | https://github.com/melonDS-emu/melonDS |
| Tag | `1.1` |
| Commit | `b86390e4428bf38ce4c1ce0e9ca446d6d25955e8` (2025-11-18) |
| Licence | GPL-3.0-or-later (file headers; `LICENSE`). Bundled: teakra (MIT, `src/teakra/LICENSE`), blip-buf (LGPL-2.1-or-later), tiny-AES-c (Unlicense), xxhash (BSD-2-Clause), fatfs (FatFs licence, `src/fatfs/LICENSE.txt` / file headers), sha1 (public domain, file header), FreeBIOS (BSD-2-Clause style, `freebios/drastic_bios_readme.txt`) |
| Local clone used | `origin` = official URL, read through `git archive 1.1` only |
| Export | 254 upstream paths and original hashes in `UPSTREAM.sha256` |
| Verification | `tools/import_melonds.py` hashed all 254 files against `UPSTREAM.sha256` (this directory, unchanged copy of the N-3 manifest) before copying: 254 / 254 equal, 0 missing, 0 extra |
| Imported | 219 files. Not imported: `freebios/*.bin` (2 prebuilt BIOS images; binaries are not allowed in the repository; `src/FreeBIOS.cpp` holds the same BIOS as C arrays and is what is built) and the JIT-only directories `src/dolphin/`, `src/ARMJIT_A64/`, `src/ARMJIT_x64/` (33 files; never compiled: interpreter-only build) |
| Modifications | 5 files. Three files (`src/DSi_AES.cpp`, `src/DSi.cpp`, `src/DSi_NAND.cpp`): DSi-only key constants zeroed (S2). The destructor in `src/SPU.cpp` frees the output buffer (D-135). The same file uses a replacement interpolation recurrence dated 2026-12-14. On 2026-12-14 the savestate loader in `src/Savestate.cpp` stopped writing header lengths when reading a state. See `GOOSEYARC_MODIFICATIONS.md`. Their hashes therefore differ from `UPSTREAM.sha256`; every other imported file is byte-identical to the tag. |

## How GooseyArc builds it

`cores/melonds/src/main/cpp/CMakeLists.txt` compiles the Nintendo DS part of the upstream `core` target (interpreter,
software renderer, no JIT, no OpenGL, no GDB stub, no Qt front-end) plus the DSi files the DS classes still link
against, teakra and blip-buf, together with the GooseyArc adapter `melonds_core.cpp` (GPL-3.0-only) into
`libga_melonds.so`. `version.h` is generated from `src/version.h.in` at build time.
