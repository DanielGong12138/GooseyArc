# SPDX-License-Identifier: GPL-3.0-only
"""Offline integration checks. Takes a pinned upstream directory and a completed ZIP."""
from pathlib import Path
import struct
import sys
from zipfile import ZIP_STORED, ZipFile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from build_chinese_pack import checked, documents, origin, verify


def check(source, path):
    verify(path)
    meta = origin()
    docs = documents(source, meta)
    notice = docs["NOTICE.txt"].decode()
    for text in (meta["model"], meta["attribution"], meta["revision"], "CC BY 4.0",
                 "https://creativecommons.org/licenses/by/4.0/", "int8", "No endorsement"):
        if text not in notice:
            raise ValueError("Missing attribution or change record: " + text)
    entries = {"translation/zh-en/" + name: pin for name, pin in meta["outputs"].items()}
    with path.open("rb") as raw, ZipFile(path) as archive:
        if archive.namelist() != [*entries, *docs] or archive.testzip() is not None:
            raise ValueError("Archive inventory or CRC mismatch")
        for info in archive.infolist():
            if info.compress_type != ZIP_STORED or info.flag_bits != 0:
                raise ValueError("Expected plain stored entries")
            name = info.filename
            if name in docs:
                if archive.read(name) != docs[name]:
                    raise ValueError("Document mismatch: " + name)
                continue
            pin = entries[name]
            # Read the physical record as the Android mapper would, independently of ZipInfo.FileHeader.
            raw.seek(info.header_offset + 26)
            filename_length, extra_length = struct.unpack("<HH", raw.read(4))
            raw.seek(filename_length + extra_length, 1)
            if raw.tell() != pin["offset"] or info.file_size != pin["bytes"]:
                raise ValueError("Unmappable entry: " + name)
            data = bytearray(raw.read(pin["bytes"]))
            checked(name, data, pin)
            data[-1] ^= 1
            try:
                checked(name, data, pin)
            except ValueError:
                print("PASS stored range, SHA-256 and corruption rejection:", name)
            else:
                raise ValueError("Accepted a one-bit change: " + name)
    print("PASS exact upstream model card, bilingual attribution, license, ZIP entries and CRC")


if __name__ == "__main__":
    if len(sys.argv) != 3:
        raise SystemExit("Usage: check_chinese_pack.py SOURCE_DIR ARCHIVE")
    check(Path(sys.argv[1]), Path(sys.argv[2]))
