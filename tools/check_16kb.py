#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Checks that every native library inside APK/AAB files is 16 KB page compatible.

For each lib/**/*.so (APK) or base/lib/**/*.so (AAB):
  * every PT_LOAD segment has p_align >= 0x4000 (16 KiB);
  * in APKs the entry is stored uncompressed and its data offset is 16 KiB aligned.
Exit code 1 on any failure. Standard library only.

Usage: python tools/check_16kb.py <file.apk|file.aab> [...]
"""
import struct
import sys
import zipfile

PAGE = 0x4000
PT_LOAD = 1


def load_aligns(data: bytes):
    if data[:4] != b"\x7fELF":
        raise ValueError("not an ELF file")
    is64 = data[4] == 2
    endian = "<" if data[5] == 1 else ">"
    if is64:
        phoff, = struct.unpack_from(endian + "Q", data, 0x20)
        phentsize, phnum = struct.unpack_from(endian + "HH", data, 0x36)
    else:
        phoff, = struct.unpack_from(endian + "I", data, 0x1C)
        phentsize, phnum = struct.unpack_from(endian + "HH", data, 0x2A)
    aligns = []
    for i in range(phnum):
        off = phoff + i * phentsize
        p_type, = struct.unpack_from(endian + "I", data, off)
        if p_type != PT_LOAD:
            continue
        if is64:
            p_align, = struct.unpack_from(endian + "Q", data, off + 0x30)
        else:
            p_align, = struct.unpack_from(endian + "I", data, off + 0x1C)
        aligns.append(p_align)
    return aligns


def data_offset(zf: zipfile.ZipFile, info: zipfile.ZipInfo) -> int:
    with open(zf.filename, "rb") as f:
        f.seek(info.header_offset)
        header = f.read(30)
        name_len, extra_len = struct.unpack("<HH", header[26:30])
        return info.header_offset + 30 + name_len + extra_len


def check(path: str) -> int:
    failures = 0
    count = 0
    is_apk = path.lower().endswith(".apk")
    with zipfile.ZipFile(path) as zf:
        for info in zf.infolist():
            name = info.filename
            if not name.endswith(".so") or "/lib/" not in "/" + name:
                continue
            count += 1
            problems = []
            aligns = load_aligns(zf.read(info))
            bad = [a for a in aligns if a < PAGE]
            if bad:
                problems.append("LOAD align %s < 0x4000" % [hex(a) for a in bad])
            if is_apk:
                if info.compress_type != zipfile.ZIP_STORED:
                    problems.append("compressed in APK")
                elif data_offset(zf, info) % PAGE != 0:
                    problems.append("zip data offset not 16 KiB aligned")
            status = "FAIL" if problems else "ok"
            print("%-4s %s  (LOAD align %s)%s" % (status, name, ",".join(hex(a) for a in aligns), (" - " + "; ".join(problems)) if problems else ""))
            failures += bool(problems)
    if count == 0:
        print("note: no native libraries found in", path)
    return failures


def main(argv):
    if len(argv) < 2:
        print(__doc__)
        return 2
    total = 0
    for p in argv[1:]:
        print("==", p)
        total += check(p)
    print("RESULT:", "PASS" if total == 0 else "FAIL (%d)" % total)
    return 1 if total else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
