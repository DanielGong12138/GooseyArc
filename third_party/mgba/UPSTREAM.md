# mGBA — upstream source record (corresponding source)

> GooseyArc integration record. Internal development and local tests only (2026-12-01).
> Public release of the integrated build has not been approved. See `compliance/components.json`.

| Item | Value |
|---|---|
| Project | mGBA (Game Boy / Game Boy Color / Game Boy Advance emulator) |
| Official repository | https://github.com/mgba-emu/mgba |
| Tag | `0.10.5` (latest stable tag at the time of selection) |
| Commit | `26b7884bc25a5933960f3cdcd98bac1ae14d42e2` (2025-03-08) |
| Licence | MPL-2.0 (`LICENSE`); bundled helpers: blip_buf 1.1.0 (LGPL-2.1-or-later per the notice in `src/third-party/blip_buf/blip_buf.c`; licence text `src/third-party/blip_buf/license.txt`), inih (BSD-3-Clause, `src/third-party/inih/LICENSE.txt`) |
| Copyright | Copyright © 2013 – 2022 Jeffrey Pfau (per upstream README) and contributors |
| Local clone used | `origin` = https://github.com/mgba-emu/mgba.git, working tree clean, tag present |
| Export command | `git -c core.autocrlf=false archive --format=tar --prefix=mgba/ 0.10.5 LICENSE README.md CHANGES CMakeLists.txt version.cmake include src/core src/gb src/gba src/sm83 src/arm src/util src/feature src/third-party/inih src/third-party/blip_buf res/licenses src/platform/posix` |
| Files | 350 original inputs, 342 byte-identical to the tag. The original hashes remain in `UPSTREAM.sha256`. |
| Modifications | GooseyArc, 2026-12-14. In `include/mgba-util/common.h` the Windows-only constructor macro adapted from a third-party example was replaced with an explicit unsupported-target diagnostic. Android uses the unchanged Clang branch. The upstream manifest retains the original hash. The Android header SHA-256 is `b8275709d02b6c5f8da5dc14159c5660b22a332dc263391f6addb1b5be9400d2`. |

## GooseyArc changes on 2026-12-15

These five mGBA files remain under MPL-2.0. GooseyArc uses optional linear Game Pak windows for larger images. The adapter owns the extra memory. Standard cartridges keep their mirrored windows. The Matrix mapper and save peripherals retain their own address handling.

| File | Change | Updated SHA-256 |
|---|---|---|
| `include/mgba/internal/arm/isa-inlines.h` | Refresh the instruction window during a pipeline refill across a boundary | `efe37a62e1e424f4741f22c3655f950ded6e466912fddbcbc99c9109f7c0c401` |
| `include/mgba/internal/gba/memory.h` | Add optional pointers for the second and third windows | `fe96171fb93b7d03b2b3b5f01cdadd2f5411da78a86ee27759eaf76aa7e0fb39` |
| `src/arm/arm.c` | Refresh the window as sequential ARM and Thumb execution crosses a boundary | `b0a6bae6eaa3b9991f0518ec502cb9db68df377d98df9f8c245d0ca44f90d7dc` |
| `src/gba/memory.c` | Select the correct window for instruction fetches, data, DMA and patch accesses | `f0088f4d445c3c2904859da2eb9d33d2b1781b6ccb31c8d818f971aa66d18475` |
| `src/gba/serialize.c` | Validate the saved instruction offset and reconstruct a zero-valued ARM or Thumb prefetch pair across adjacent Game Pak windows without I/O reads | `93c250ade6b814e564802535b79de5bdeb912a28c7f6f43efd3e3a8ca3e7c5a4` |

## GooseyArc changes on 2026-12-16

The MPL-2.0 file `src/gba/gba.c` now handles failed ROM allocations before reading, copying or checksumming mirrored, trimmed and Matrix images. On failure the caller retains the input file. The updated SHA-256 is `4bba9ec44b62fb15370d5acd31acf4225c253f7cf3ec7e3ee502db8ddd104d12`.

## GooseyArc linear WS2 EEPROM changes on 2026-12-16

Little Goosey contributors, assisted by Codex, changed the following MPL-2.0 files. The hashes below supersede the earlier revisions of the same paths. Preserve the original notices and supply these files with the corresponding source.

The GooseyArc adapter sets the high-window flag from the actual image size before reset. For linear images above 80 MiB this extends the [large-cartridge EEPROM addressing rule](https://mgba-emu.github.io/gbatek/#gbacartbackupeeprom) to WS2. Halfword EEPROM transactions still use `0x0DFFFF00–0x0DFFFFFF`. The remainder of that window can hold ROM without triggering EEPROM detection. Smaller images and Matrix cartridges retain their previous behavior.

| File | Change | Updated SHA-256 |
|---|---|---|
| `include/mgba/internal/gba/memory.h` | Track the upper WS2 image and share the EEPROM address test | `fa8c1a0b9ed178a57a4f1057d81ea1c7ab65d3b40d387b8b72592a9a7cf04282` |
| `src/gba/memory.c` | Apply the address test on CPU halfword reads and writes | `a0a6b53f48b481a0696270afc9018084078c970ee0d8bd147406c7e7f7724c6d` |
| `src/gba/dma.c` | Apply the same test to DMA halfword sources and destinations | `a032f2a736d2a3b49423aea3f1788b60125d989e0363162a0a09980717a5dac4` |

## GooseyArc Matrix tail reads on 2026-12-16

Little Goosey contributors, assisted by Codex, modified the MPL-2.0 file `src/gba/cart/matrix.c`.
A failed Matrix seek no longer reads from the previous cursor. A short mapping fills only the unavailable
bytes with `0xFF` so the result is independent of the previously mapped page, including on state restore.
The file retains the upstream copyright and license notice. Include it with the corresponding source.
Modified SHA-256 is `d97d427aa0345d24eb5949a4b774e3a3e9d9cf044442dc321d22aaf7eeed747b`.

## What is not exported, and why

Only the parts the GB / GBC / GBA core needs (plus licences, README, CHANGES and the upstream build files for reference) are kept.
Not exported: front-ends and ports (`src/platform/*` except `posix/memory.c`), Qt / SDL, scripting, debugger front-ends,
`res/` (shaders and other resources — the project excludes shader packs, EXCLUSION_LIST), `cinema/` test data, `tools/`, and
the other bundled third-party libraries (zlib, libpng, LZMA SDK, SQLite, discord-rpc), which are not built.
The complete upstream source for the tag is the official repository at the commit above.

## How GooseyArc builds it

`cores/mgba/src/main/cpp/CMakeLists.txt` compiles an explicit list of these files together with the GooseyArc adapter
(`mgba_core.c`, GPL-3.0-only) and `version.c` (the generated form of `src/core/version.c.in` with the tag values) into
`libga_mgba.so`, with the project NDK (r28c 28.2.13676358, clang) for arm64-v8a, armeabi-v7a and x86_64, 16 KB page size,
`-DM_CORE_GB -DM_CORE_GBA -DDISABLE_THREADING`. Upstream code is compiled with `-w` (its warnings are not modified);
the adapter is compiled with `-Wall -Wextra -Werror`.

This library is included in the internal mGBA and dual-core variants. See `app/build.gradle.kts` for the build profiles.
