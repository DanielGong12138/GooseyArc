# GooseyArc · melonDS source credits and change index

[MELONDS-FILES.csv](MELONDS-FILES.csv) covers the 219 selected upstream files under third_party/melonds. The SHA-256 column identifies the distributed source bytes. Git blob IDs refer to public upstream files. The direct source column lists 69 CMake inputs across the NDS, DSi, Teakra and audio lists. A blank cell can mean a header, generated input, documentation, licence or source excluded from direct compilation.

## Core

[melonDS 1.1](https://github.com/melonDS-emu/melonDS/tree/b86390e4428bf38ce4c1ce0e9ca446d6d25955e8) is GPL-3.0-or-later, with separately licensed components below. The combined GooseyArc work uses version 3. Keep the project LICENSE, README, individual notices and third_party/melonds/GOOSEYARC_MODIFICATIONS.md with the sources. The latter describes the DSi constant changes, output buffer release, independent interpolation implementation and the 2026-12-14 change to prevent writes while loading a state. See [the change log](../third_party/melonds/GOOSEYARC_MODIFICATIONS.md) and [the savestate patch](../third_party/melonds/GOOSEYARC_PATCHES/0003-savestate-read-only.patch). Six files without individual licence headers are identified under the parent project in the CSV, with first and latest public revisions at their paths.

The GBA cartridge save routines in src/GBACart.cpp credit DeSmuME. The credits below follow the [DeSmuME GBA slot implementation](https://github.com/TASEmulators/desmume/blob/11cf901336d77574e0f2c3482e130e05fa5f03e4/desmume/src/addons/slot2_gbagame.cpp) available before the [melonDS port](https://github.com/melonDS-emu/melonDS/commit/5ad85f15c1858108665329fada39d67edc408b39). The precise donor revision is unspecified.

- Copyright (C) 2009 CrazyMax
- Copyright (C) 2009-2016 DeSmuME team
- GPL-2.0-or-later, conveyed with this combined work under GPL version 3, without warranty. See LICENSE.

## Component boundaries

- FreeBIOS is the replacement implementation by Gilead Kutnick, 2013. Preserve the two-clause BSD notices in the assembly, generated source and [readme](https://github.com/melonDS-emu/melonDS/blob/1.1/freebios/drastic_bios_readme.txt) and reproduce the complete notice and disclaimer in binary distribution materials.
- The C SHA-1 implementation retains Steve Reid's public-domain dedication and its provenance notes. The C++ include wrapper src/sha1/sha1.hpp was [added by Arisotura](https://github.com/melonDS-emu/melonDS/commit/235da420c8ac0bcec5a21db6f3cce4ae190fb7c5) under the parent project. Preserve the GPL terms for melonDS changes and the wrapper.
- tiny-AES-c retains the full Unlicense in src/tiny-AES-c/unlicense.txt. The source selection also includes aes.c, aes.h, aes.hpp and README.md.
- Teakra, Copyright (c) 2018 Weiyi Wang. Retain the complete [MIT licence](https://github.com/melonDS-emu/melonDS/blob/1.1/src/teakra/LICENSE). Of 63 selected files, 39 match the MIT baseline at 01db7cdd00aabcce559a8dddce8798dabb71949b and 24 contain subsequent melonDS edits. The CSV lists the relevant public revisions by Arisotura and Nadia Holmquist Pedersen. Preserve the MIT grant for original material and convey the integrated modifications with the GPL work. Keep the acknowledgements in decoder.md and ocem.md.
- Individual notices for blip_buf, FatFs and xxHash also apply. This index supplements the original notices and licence texts.
