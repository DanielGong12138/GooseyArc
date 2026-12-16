# THIRD_PARTY_NOTICES

Copyright © 2026 Little Goosey · Original GooseyArc work. Codex and Claude assisted development.
Existing authors retain their own attribution and third-party materials retain their individual licences.

GooseyArc is free software licensed under the GNU General Public License version 3 only
(SPDX: GPL-3.0-only, see LICENSE). The GPL covers the software and artwork identified under it. It does not grant separate rights to use the
names "GooseyArc", "小鹅酱模拟器", "Little Goosey" or the goose-head logo as trademarks.

This package also contains the third-party components below. Full licence texts are in `licenses/`
and inside the app (Settings → App → Open-source licences, and About GooseyArc → Third-party open-source licences).
Master inventory with audit status and per-component obligations: `compliance/components.json`;
SBOM: `compliance/sbom.cdx.json` (CycloneDX 1.5); exact Maven artifacts: `compliance/runtime-artifacts.txt`.
See [build instructions](README.md) and [file digests](SHA256SUMS.txt).
Core notices updated 2026-12-16.

## Release packages (APK / AAB delivered to users)

| Component | Version | Licence | Copyright | Project |
|---|---|---|---|---|
| AndroidX (Jetpack) libraries, incl. the prebuilt native libraries libandroidx.graphics.path.so and libdatastore_shared_counter.so | see compliance/runtime-artifacts.txt | Apache-2.0 | The Android Open Source Project | https://developer.android.com/jetpack/androidx |
| Protocol Buffers (repackaged in AndroidX DataStore as `datastore-preferences-external-protobuf`) | 1.1.7 (AndroidX artifact; protobuf 4.28.2) | BSD-3-Clause | Copyright 2008 Google Inc. | https://github.com/protocolbuffers/protobuf |
| Kotlin Standard Library | 2.2.0 | Apache-2.0 | JetBrains s.r.o. and Kotlin Programming Language contributors | https://kotlinlang.org |
| kotlinx.coroutines | 1.10.2 | Apache-2.0 | JetBrains s.r.o. and contributors | https://github.com/Kotlin/kotlinx.coroutines |
| kotlinx.serialization | 1.7.3 | Apache-2.0 | JetBrains s.r.o. and contributors | https://github.com/Kotlin/kotlinx.serialization |
| Okio | 3.4.0 | Apache-2.0 | Square, Inc. | https://github.com/square/okio |
| JSpecify | 1.0.0 | Apache-2.0 | The JSpecify Authors | https://jspecify.dev |
| JetBrains Java Annotations | 23.0.0 | Apache-2.0 | JetBrains s.r.o. | https://github.com/JetBrains/java-annotations |
| Guava ListenableFuture | 1.0 | Apache-2.0 | The Guava Authors | https://github.com/google/guava |
| LLVM libc++, libc++abi, libunwind and compiler-rt builtins (Android NDK r28c, statically linked) | 28.2.13676358 (clang 19.0.1, r530567e) | Apache-2.0 WITH LLVM-exception (legacy parts NCSA / MIT; notices in `licenses/LLVM-runtimes-NOTICE-NDK-r28c.txt`) | LLVM Project contributors; University of Illinois at Urbana-Champaign | https://llvm.org |
| Noto Sans SC glyph outlines (wordmark artwork only; no font file) | weight 900 | OFL-1.1 | Copyright 2014-2021 Adobe, with Reserved Font Name 'Source' | https://github.com/notofonts/noto-cjk |

## Protocol Buffers notice (BSD-3-Clause, reproduced as required for binary distribution)

Copyright 2008 Google Inc. All rights reserved. Redistribution and use in source and binary forms, with or
without modification, are permitted provided that the conditions in `licenses/BSD-3-Clause-protobuf.txt`
are met. THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS" AND ANY EXPRESS OR
IMPLIED WARRANTIES ARE DISCLAIMED (full text in that file).

## Emulator cores

The component inventory in the application identifies the cores included in that build.
The dual-core build contains mGBA and melonDS. The corresponding source package includes
`third_party/mgba` and `third_party/melonds` for those cores. No commercial game ROM or proprietary firmware is supplied.
The melonDS [file inventory](licenses/MELONDS-FILES.csv) and [notices](licenses/MELONDS-NOTICES.md) identify the selected source files, notices and dated changes, including the read-only load fix in `src/Savestate.cpp`.
The GooseyArc adapter entry points `mgba_core.c` and `melonds_core.cpp` are GPL-3.0-only.
The generated `cores/mgba/src/main/cpp/version.c` retains the upstream template's MPL-2.0
notice, Copyright (c) 2013-2016 Jeffrey Pfau.

| Component | Version | Licence | Copyright | Project |
|---|---|---|---|---|
| mGBA (GooseyArc removed a Windows-only macro on 2026-12-14, extended linear ROM addressing on 2026-12-15, then added ROM allocation checks, narrowed the EEPROM port for large linear images and fixed short Matrix page reads on 2026-12-16. See `third_party/mgba/UPSTREAM.md`.) | 0.10.5 (26b7884bc25a5933960f3cdcd98bac1ae14d42e2) | MPL-2.0 | Copyright (c) 2013-2022 Jeffrey Pfau and contributors | https://github.com/mgba-emu/mgba |
| blip_buf (in mGBA) | 1.1.0 | LGPL-2.1-or-later | Copyright (C) 2003-2009 Shay Green | https://code.google.com/archive/p/blip-buf |
| inih (in mGBA) | as bundled in mGBA 0.10.5 | BSD-3-Clause | Copyright (c) 2009, Ben Hoyt (LICENSE.txt), Copyright (C) 2009-2020, Ben Hoyt (ini.c and ini.h) | https://github.com/benhoyt/inih |
| CRC-32 table (in mGBA `src/util/crc32.c`) | as bundled | LicenseRef-Gary-Brown-CRC32 ("use ... as desired without restriction") | Copyright (C) 1986 Gary S. Brown | — |
| MurmurHash3 (in mGBA `src/util/hash.c`) | as bundled | public domain (LicenseRef-PublicDomain) | Austin Appleby | — |
| mingw-w64 getopt.h (mGBA source only, excluded from Android compilation) | as bundled | public domain declaration in `licenses/PublicDomain-declarations.txt` | mingw-w64 contributors | — |
| melonDS (modified by GooseyArc on 2026-12-13, DSi key constants zeroed and SPU output buffer released on teardown, SPU coefficients independently implemented and read-only state loads protected on 2026-12-14, see `third_party/melonds/GOOSEYARC_MODIFICATIONS.md`) | 1.1 (b86390e4428bf38ce4c1ce0e9ca446d6d25955e8) | GPL-3.0-or-later | Copyright 2016-2025 melonDS team (Arisotura and contributors) | https://melonds.kuribo64.net |
| FreeBIOS (in melonDS) | as bundled in melonDS 1.1 | BSD-2-Clause | Copyright (c) 2013, Gilead Kutnick | — |
| FatFs (in melonDS) | R0.14b | LicenseRef-FatFs (`licenses/FatFs-ChaN.txt`) | Copyright (C) 2014, 2018, 2019, 2021, ChaN (see below) | http://elm-chan.org/fsw/ff/ |
| xxHash (in melonDS) | 0.8.3 | BSD-2-Clause | Copyright (C) 2012-2023 Yann Collet (xxhash.c and xxhash.h), Copyright (C) 2019-2021 Yann Collet (xxh3.h) | https://github.com/Cyan4973/xxHash |
| Teakra (original MIT source, integrated with later melonDS changes under the parent GPL terms) | as bundled in melonDS 1.1 | MIT AND GPL-3.0-or-later | Copyright (c) 2018 Weiyi Wang. Integrated changes by Arisotura and Nadia Holmquist Pedersen | https://github.com/wwylele/teakra |
| tiny-AES-c (in melonDS) | as bundled in melonDS 1.1 | Unlicense | kokke and contributors | https://github.com/kokke/tiny-AES-c |
| SHA-1 in C (sha1.c and sha1.h in melonDS) | as bundled in melonDS 1.1 | public domain (LicenseRef-PublicDomain) | Steve Reid | — |
| blip_buf (in melonDS) | as bundled in melonDS 1.1 | LGPL-2.1-or-later | Copyright (C) 2003-2009 Shay Green | https://code.google.com/archive/p/blip-buf |

FreeBIOS notice (BSD-2-Clause, reproduced as required for binary distribution): Copyright (c) 2013, Gilead Kutnick. All rights
reserved. Redistribution and use in source and binary forms, with or without modification, are permitted provided that the
conditions in `licenses/BSD-2-Clause-FreeBIOS.txt` are met; provided "AS IS", without warranty (full text in that file).
xxHash and Teakra notices: `licenses/BSD-2-Clause-xxhash.txt`, `licenses/MIT-teakra.txt`.

### Source and rebuild notes for the internal cores

- FatFs R0.14b retains ChaN's individual source notices in `src/fatfs` under melonDS. The dates are
  2021 for `ff.c` and `ff.h`, 2014 for `ffunicode.c`, 2018 for `ffsystem.c` and 2019 for `diskio.h`.
  The `20xx` in the upstream licence template is a placeholder. Retain the copyright notices,
  redistribution condition and disclaimer in the source files.
- The public-domain declarations for SHA-1 apply to the C implementation and C header.
  The C++ wrapper `sha1.hpp` is handled under the parent melonDS licence.
- mGBA covered source remains available under MPL-2.0. For this larger work, under
  MPL section 3.3, covered files are also available under GPLv3 in combination with
  the GPL code. This does not change the terms of other third-party files.
- For each blip_buf copy we provide the library and complete application build sources
  for replacement and relinking under LGPL 2.1 section 6(a). Users may modify for
  their own use and reverse engineer to debug such changes. No original signing key
  is needed. A purchase covers delivery and imposes no extra licence restrictions.
- The static blip_buf copies have separate source trees and use the LGPL version 2.1 or later.
  The licence text is in `licenses/LGPL-2.1.txt`. The inih licence and disclaimer are in
  `licenses/BSD-3-Clause-inih.txt`.
- To rebuild with a modified blip_buf, unpack the corresponding dual-core source package and follow its
  toolchain instructions, including tools/translation/README.md for the model assets.
  Modify `third_party/mgba/src/third-party/blip_buf/` or `third_party/melonds/src/blip-buf/` as appropriate.
  From the source root, use `./gradlew :app:assembleWebProduction` for an enabled website channel
  or `./gradlew :app:assemblePlayProduction` for an enabled Play channel. Either target rebuilds
  the shared APK. No Play bundle or developer signing key is required for local installation.
  Only for a development snapshot with both channels pending, run
  `./gradlew -Pgooseyarc.localPlayCandidate=true :app:assemblePlayProduction`.
  The CMake source lists are in `cores/{mgba,melonds}/src/main/cpp/CMakeLists.txt`.
  Follow [the relinking guide](tools/relink/README.md) to sign the APK with your own key and install
  on an isolated test device or emulator with no existing copy of the same package.

## M2M100 418M · offline language data

Copyright (c) Facebook, Inc. and its affiliates.

[Model release and tokenizer](https://huggingface.co/facebook/m2m100_418M/tree/55c2e61bbf05dfb8d7abccdc3fae6fc8512fd636). The optional weights use row-wise quantization. The base package contains an adapted BPE dictionary and the pinned digest. Include the copyright and MIT text with the separate weights too. See the [full MIT notice](licenses/MIT-M2M100.txt). This notice applies to distributions containing those language resources.

## MultilabelBrailleOCR · base_ml_model_v2

Copyright (c) 2025 Wicus van der Linden

[Original six-dot classifier assets](https://github.com/WvdL12/MultilabelBrailleOCR/tree/ac4141943cf026c3cba247ec40cf653e349cb995) repackaged for local inference. The [MIT text](licenses/MIT-Braille.txt) accompanies the weights.


### Additional source attribution

The Flash read and write routines in melonDS GBACart.cpp refer to [DeSmuME slot2_gbagame.cpp](https://github.com/TASEmulators/desmume/blob/11cf901336d77574e0f2c3482e130e05fa5f03e4/desmume/src/addons/slot2_gbagame.cpp).
Copyright (C) 2009 CrazyMax and Copyright (C) 2009-2016 DeSmuME team. GPL-2.0-or-later, used here under [GPL version 3](LICENSE). The upstream attribution remains intact.

## binjnes · FC / NES

[Source revision](https://github.com/binji/binjnes/tree/e2f5871a28ff189daa82b70be9324a42e2aaf9fd) · [modified files](third_party/binjnes/CHANGES.md) · [MIT licence text](licenses/MIT-binjnes.txt)

Source headers include Copyright (C) 2017 Ben Smith, Copyright (C) 2018 Ben Smith and Copyright (C) 2021 Ben Smith.

Copyright 2021 Ben Smith

Permission is hereby granted, free of charge, to any person obtaining a copy of
this software and associated documentation files (the "Software"), to deal in
the Software without restriction, including without limitation the rights to
use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies
of the Software, and to permit persons to whom the Software is furnished to do
so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
THE SOFTWARE.

## Optional English to Chinese language data

The optional local development pack uses derived weights and tokenizer data from [Helsinki-NLP/opus-mt-en-zh](https://huggingface.co/Helsinki-NLP/opus-mt-en-zh/tree/408d9bc410a388e1d9aef112a2daba955b945255). Its [modification notice](tools/translation/OPUS-NOTICE.txt) and the [Apache License 2.0](licenses/Apache-2.0.txt) are included in the pack. The model and its training and evaluation datasets are not included in this repository.
