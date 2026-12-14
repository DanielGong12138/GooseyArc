# GooseyArc modifications to melonDS 1.1 (GPL-3.0 §5(a))

| # | Date | Files | Change | Why |
|---|---|---|---|---|
| S2 | 2026-12-13 | `src/DSi_AES.cpp`, `src/DSi.cpp`, `src/DSi_NAND.cpp` | Every hexadecimal literal on 23 marked lines (53 literals for DSi-only key constants K1–K7) replaced by zero. Each changed line ends with `/* GooseyArc S2: zeroed */`; each file carries a "Modified by GooseyArc, 2026-12-13" notice after the upstream licence comment. Nothing else changed. | The production core excludes DSi secrets. The Android integration runs Nintendo DS mode only (`melonDS::NDS`, never `melonDS::DSi`); these constants are reached only from `melonDS::DSi` and `DSi_NAND::NANDImage`. |
| D-135 | 2026-12-13 | `src/SPU.cpp` | Release the last output buffer in the SPU destructor. | InitOutput allocates a buffer with malloc and releases it only on resize. The final allocation was lost on core teardown. |
| Release review | 2026-12-14 | `src/SPU.cpp` | Replace the power, factorial and recursive cosine helpers with an independently written term recurrence for the 256 fixed-point interpolation coefficients. | Avoid distributing code of uncertain provenance. |
| Save states | 2026-12-14 | `src/Savestate.cpp` | Only write section and state lengths when saving. Loading still marks the state as finished. | A caller may supply a read-only input buffer. |

## Reproducing

The included modified source is ready to build. No external source export is required for Gradle.
For an optional provenance check, use the official tag and commit in `UPSTREAM.md`. Place a copy of
`UPSTREAM.sha256` at the root of an empty export directory and place exactly its 254 original entries
under `src/` relative to that root, without line ending conversion. Keep this directory outside the project.
`python -I tools/import_melonds.py <export_root> --dest <new_directory>` checks that export and
reconstructs the selected source files separately (line list
`S2_LINES`; the expected number of literals per line is checked). The importer also applies `patch_spu` to the upstream destructor and interpolation helpers. `GOOSEYARC_PATCHES/0001-s2-zero-dsi-key-constants.patch`
shows the same change as a **redacted** diff (removed lines show `0x<REDACTED>`): the original values are never written
into this repository, its commits, documents or logs.

D-135 is recorded as a separate unified diff in `GOOSEYARC_PATCHES/0002-spu-output-release.patch`.
The SHA-256 of the original `src/SPU.cpp` remains in `UPSTREAM.sha256`. The 2026-12-14 change is reproduced by the importer from the pinned source using a SHA-256 check on the replaced span. Its deleted text is deliberately omitted from patch materials. Applying the importer twice to the same text fails.

`patch_savestate` checks the original SHA-256 for `src/Savestate.cpp` before changing `Savestate::Finish()`. The same edit is provided as `GOOSEYARC_PATCHES/0003-savestate-read-only.patch`. Use either the importer or the patch on the original file. The source index is [MELONDS-FILES.csv](../../licenses/MELONDS-FILES.csv).

## Checking

`python -I tools/scan_dsi_constants.py --upstream <official-clone> --objdump <ndk llvm-objdump> <libga_melonds.so ...>` reads the original values
at run time from the official clone (`git -C <official-clone> show 1.1:<path>`), keeps them in memory and prints
counts only: source tree (hex literals, 16-literal runs) and each library (16/8/4-byte patterns in both byte orders,
AArch64 movz/movk and ARMv7 movw/movt pairs). Use the unpatched export as the positive control. Check each freshly built library separately.

## Not covered by S2

S2 is an engineering measure for the Nintendo DS build. DSi and JIT require separate review.
All upstream copyright, licence and source distribution requirements remain applicable.
