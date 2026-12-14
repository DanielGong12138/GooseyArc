#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
# Copyright (C) 2026 Little Goosey contributors
"""Imports the verified melonDS 1.1 source export into third_party/melonds (D-133 §六).

Usage: python -I tools/import_melonds.py <export_root> [--dest third_party/melonds] [--log <file>]

<export_root> contains src/ and the pinned UPSTREAM.sha256 manifest.
See third_party/melonds/GOOSEYARC_MODIFICATIONS.md for the expected layout. Every file is hashed and compared BEFORE it is copied; any
mismatch, missing or extra file stops the import with nothing written.

Not imported: the two prebuilt FreeBIOS images (freebios/*.bin): binary files are not allowed in the repository
(tools/check_independence.py) and are not needed, because src/FreeBIOS.cpp already carries the same BIOS as C arrays
and is what the build compiles. Their hashes are still checked. Also not imported: the JIT-only
directories (SKIP_PREFIX), which this interpreter-only build never compiles.

S2 patch: on the lines listed in S2_LINES
(upstream 1.1 line numbers) every hexadecimal literal is replaced by zero. The expected number of literals per line is
checked, so a different upstream file fails instead of being patched wrongly. The DSi-only key constants K1..K7 are
reached only from melonDS::DSi / DSi_NAND::NANDImage; GooseyArc constructs melonDS::NDS only. No constant value is
ever printed or written by this script: only counts.

D-135 also frees the final malloc-allocated output buffer in SPU::~SPU().
For the interpolation table, replace the upstream cosine helpers without shipping their bodies.
"""
import argparse
import hashlib
import os
import re
import shutil
import sys

DATE = "2026-12-13"
# file -> {upstream line number: expected hex literal count}
S2_LINES = {
    "src/DSi_AES.cpp": {84: 1, 85: 1, 88: 1, 89: 1, 90: 1, 98: 1, 99: 1, 101: 1, 102: 1, 103: 1, 530: 16},
    "src/DSi.cpp": {339: 1, 340: 1, 873: 16},
    "src/DSi_NAND.cpp": {87: 1, 88: 1, 91: 1, 92: 1, 93: 1, 94: 1, 100: 1, 101: 1, 102: 1},
}
S2_WHAT = {
    "src/DSi_AES.cpp": "K1 (key derivation constant, DeriveNormalKey) and K2-K4 (fixed KeyX/KeyY parts of AES slots 0, 1, 3, Reset)",
    "src/DSi.cpp": "K5 (modcrypt KeyX fixed part, DecryptModcryptArea) and K6 (boot2 key, LoadNAND)",
    "src/DSi_NAND.cpp": "K7 (fixed KeyX/KeyY parts of the NAND FAT and ES keys, NANDImage constructor)",
}
SKIP_SUFFIX = (".bin",)
# JIT-only directories: never compiled (no JIT_ENABLED, D-133 §6.3) and only included by the JIT sources; dolphin/
# also carries files under a licence that is not on the GooseyArc whitelist. Hash-checked, not imported.
SKIP_PREFIX = ("src/dolphin/", "src/ARMJIT_A64/", "src/ARMJIT_x64/")
HEX = re.compile(r"0x[0-9A-Fa-f]+")


def zero(m):
    return "0x00" if len(m.group(0)) <= 4 else "0x00000000"


def patch(rel, text):
    lines = text.split("\n")
    changed = 0
    for no, want in sorted(S2_LINES[rel].items()):
        line = lines[no - 1]
        got = len(HEX.findall(line))
        if got != want:
            raise SystemExit("S2: %s:%d has %d hex literals, expected %d - upstream differs, nothing written" % (rel, no, got, want))
        new = HEX.sub(zero, line)
        lines[no - 1] = new.rstrip() + " /* GooseyArc S2: zeroed */"
        changed += got
    # GPL-3.0 §5(a) notice right after the upstream licence comment (first line that is exactly "*/")
    end = lines.index("*/")
    note = ["", "/*",
            "    Modified by GooseyArc, %s: DSi-only key constants zeroed (D-133 S2 patch," % DATE,
            "    third_party/melonds/GOOSEYARC_MODIFICATIONS.md). Affected: %s." % S2_WHAT[rel],
            "    Every hexadecimal literal on the marked lines (\"GooseyArc S2: zeroed\") was replaced by zero; nothing",
            "    else in this file was changed. GooseyArc runs Nintendo DS mode only (melonDS::NDS, never melonDS::DSi),",
            "    which never executes this code.",
            "*/"]
    lines[end + 1:end + 1] = note
    return "\n".join(lines), changed


def patch_spu(text):
    start = text.index("template <typename T>\nconstexpr T ipow(")
    end = text.index("// generate interpolation tables", start)
    if hashlib.sha256(text[start:end].encode("utf-8")).hexdigest() != "af2b9616c746f3eb0e5b7d974354647fda8881e6920b708838a32b8c0c0d74e7":
        raise ValueError("Unexpected SPU interpolation helpers")
    if text.count("1.0f - cosine(ratio)") != 1:
        raise ValueError("Unexpected SPU interpolation call")
    replacement = '''// Modified by GooseyArc, 2026-12-14. Independent cosine recurrence for the
// fixed 256-point interpolation table. Angles range from 0 through pi.
constexpr double interpolationCosine(double angle)
{
    const double step = -angle * angle;
    double term = 1.0;
    double sum = term;
    for (int degree = 2; degree <= 20; degree += 2)
    {
        term *= step / (degree * (degree - 1));
        sum += term;
    }
    return sum;
}

'''
    text = text[:start] + replacement + text[end:]
    text = text.replace("1.0f - cosine(ratio)", "1.0f - interpolationCosine(ratio)")
    old = "SPU::~SPU()\n{\n    Platform::Mutex_Free(AudioLock);"
    if text.count(old) != 1:
        raise ValueError("Unexpected SPU destructor")
    return text.replace(old, "SPU::~SPU()\n{\n"
                        "    // Modified by GooseyArc, 2026-12-13. Release the buffer allocated by InitOutput.\n"
                        "    free(OutputBuffer);\n"
                        "    Platform::Mutex_Free(AudioLock);")


def patch_savestate(text):
    # Keep the input pinned independently of the exporter's manifest.
    if hashlib.sha256(text.encode("utf-8")).hexdigest() != "8658f10320006f5a0925cadfd131262507fe652fb4a9c9ab3648867786891c6c":
        raise ValueError("Unexpected Savestate.cpp input")
    old = "    CloseCurrentSection();\n    WriteStateLength();\n    finished = true;"
    if text.count(old) != 1:
        raise ValueError("Unexpected Savestate::Finish")
    return text.replace(old, """    // Modified by GooseyArc, 2026-12-14: a loaded state may be read-only.
    if (Saving)
    {
        CloseCurrentSection();
        WriteStateLength();
    }
    finished = true;""")


def main():
    sys.stdout.reconfigure(encoding="utf-8")
    ap = argparse.ArgumentParser()
    ap.add_argument("export_root")
    ap.add_argument("--dest", default=os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "third_party", "melonds"))
    ap.add_argument("--log")
    a = ap.parse_args()
    src = os.path.join(a.export_root, "src")
    manifest = os.path.join(a.export_root, "UPSTREAM.sha256")
    entries = []
    for line in open(manifest, encoding="utf-8"):
        line = line.rstrip("\n")
        if line:
            sha, rel = line.split("  ", 1)
            entries.append((sha, rel))
    listed = {rel for _, rel in entries}
    on_disk = set()
    for d, _, fs in os.walk(src):
        for f in fs:
            on_disk.add(os.path.relpath(os.path.join(d, f), src).replace("\\", "/"))
    bad = [rel for sha, rel in entries if not os.path.isfile(os.path.join(src, rel))
           or hashlib.sha256(open(os.path.join(src, rel), "rb").read()).hexdigest() != sha]
    extra = sorted(on_disk - listed)
    out = []
    out.append("manifest=%s entries=%d on_disk=%d hash_ok=%d hash_bad_or_missing=%d extra=%d" % (
        os.path.basename(manifest), len(entries), len(on_disk), len(entries) - len(bad), len(bad), len(extra)))
    if bad or extra:
        print("\n".join(out))
        for p in bad + extra:
            print("PROBLEM", p)
        return 1
    if os.path.exists(a.dest):
        print("destination exists, refusing:", a.dest)
        return 1
    copied = skipped = zeroed = modified = 0
    for sha, rel in entries:
        if rel.endswith(SKIP_SUFFIX) or rel.startswith(SKIP_PREFIX):
            skipped += 1
            continue
        dst = os.path.join(a.dest, rel)
        os.makedirs(os.path.dirname(dst), exist_ok=True)
        if rel in S2_LINES:
            text = open(os.path.join(src, rel), "rb").read().decode("utf-8")
            new, n = patch(rel, text)
            with open(dst, "w", encoding="utf-8", newline="\n") as fh:
                fh.write(new)
            zeroed += n
            modified += 1
            out.append("S2 %s: lines=%d literals_zeroed=%d" % (rel, len(S2_LINES[rel]), n))
        elif rel in ("src/SPU.cpp", "src/Savestate.cpp"):
            spu = rel == "src/SPU.cpp"
            with open(os.path.join(src, rel), encoding="utf-8", newline="") as fh:
                new = (patch_spu if spu else patch_savestate)(fh.read())
            with open(dst, "w", encoding="utf-8", newline="\n") as fh:
                fh.write(new)
            modified += 1
            out.append("src/SPU.cpp released output buffer and replaced interpolation helpers" if spu else
                       "src/Savestate.cpp guarded writes while finishing a load")
        else:
            shutil.copyfile(os.path.join(src, rel), dst)
        copied += 1
    out.append("copied=%d skipped=%d modified_files=%d literals_zeroed_total=%d" % (copied, skipped, modified, zeroed))
    print("\n".join(out))
    if a.log:
        with open(a.log, "w", encoding="utf-8", newline="\n") as fh:
            fh.write("\n".join(out) + "\n")
    return 0


if __name__ == "__main__":
    sys.exit(main())
