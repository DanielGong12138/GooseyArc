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
| Files | 350 original inputs, 349 still byte-identical to the tag (`UPSTREAM.sha256`, checked against `git show 0.10.5:<path>` on 2026-12-01) |
| Modifications | GooseyArc, 2026-12-14. In `include/mgba-util/common.h` the Windows-only constructor macro adapted from a third-party example was replaced with an explicit unsupported-target diagnostic. Android uses the unchanged Clang branch. The upstream manifest retains the original hash. The Android header SHA-256 is `b8275709d02b6c5f8da5dc14159c5660b22a332dc263391f6addb1b5be9400d2`. |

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
