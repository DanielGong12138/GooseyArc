# SPDX-License-Identifier: GPL-3.0-only
"""Build the optional local English pack from verified exports, with its notices."""
from hashlib import sha256
from io import BytesIO
import json
from pathlib import Path
import sys
from zipfile import ZipFile, ZipInfo

ROOT = Path(__file__).resolve().parent
NAME = "GooseyArc-en-zh.zip"
ATTRIBUTION = "GooseyArc-en-zh-ATTRIBUTION.txt"


def attribution():
    """Use the same bilingual credits as Android without changing the mapped ZIP."""
    meta = json.loads((ROOT / "opus-origin.json").read_bytes())
    spec = meta["attribution"]
    upstream = meta["original_weights"]
    text = (ROOT / spec["file"]).read_bytes().replace(b"\r\n", b"\n")
    if sha256(text).hexdigest() != spec["sha256"]:
        raise ValueError("Model attribution digest mismatch")
    expected = (NAME, meta["local_pack"]["sha256"], meta["model"], meta["revision"],
                upstream["url"], upstream["license_url"], *meta["outputs"])
    if upstream["license"] != "CC-BY-4.0" or not all(item.encode() in text for item in expected):
        raise ValueError("Model attribution does not match the pinned sources or pack")
    return text


def build(exports):
    meta = json.loads((ROOT / "opus-origin.json").read_bytes())
    grant = meta["license_text"]
    license_text = (ROOT / grant["file"]).read_bytes().replace(b"\r\n", b"\n")
    if sha256(license_text).hexdigest() != grant["sha256"]:
        raise ValueError("Apache license digest mismatch")
    notice = (ROOT / "OPUS-NOTICE.txt").read_bytes().replace(b"\r\n", b"\n")
    if not all(meta[k].encode() in notice for k in ("model", "revision", "modifications")):
        raise ValueError("Model or modifications missing from notice")
    if meta["license_declared_by_model_card"] != "apache-2.0":
        raise ValueError("Changed license")
    artifact = BytesIO()
    with ZipFile(artifact, "w") as archive:
        for name in ("weights-opus.gam", "tokens.gam"):
            spec = meta["outputs"][name]
            path = exports / name
            if path.stat().st_size != spec["bytes"]:
                raise ValueError("Size mismatch on " + name)
            data = path.read_bytes()
            if sha256(data).hexdigest() != spec["sha256"]:
                raise ValueError("Hash mismatch on " + name)
            entry = ZipInfo("translation/en-zh/" + name)
            # Store without compression. The native reader maps the first entry in place.
            entry.create_system = 3
            archive.writestr(entry, data)
            start = entry.header_offset + len(entry.FileHeader())
            if name == "weights-opus.gam" and start != 64:
                raise ValueError("Weight alignment changed")
            print(name, "offset", start, "bytes", len(data))
        for name, data in (("NOTICE.txt", notice), ("LICENSE.txt", license_text)):
            entry = ZipInfo(name)
            entry.create_system = 3
            archive.writestr(entry, data)
    result = artifact.getvalue()
    digest = sha256(result).hexdigest()
    print(NAME, len(result), digest)
    if meta.get("local_pack") != {"bytes": len(result), "sha256": digest}:
        raise ValueError("Output does not match the pinned application pack")
    return result


def prepare(exports, destination):
    for name in (NAME, ATTRIBUTION):
        if (destination / name).exists():
            raise FileExistsError(destination / name)
    credits = attribution()
    data = build(exports)
    destination.mkdir(parents=True, exist_ok=True)
    with (destination / ATTRIBUTION).open("xb") as stream:
        stream.write(credits)
    with (destination / NAME).open("xb") as stream:
        stream.write(data)


if __name__ == "__main__":
    if len(sys.argv) != 3:
        raise SystemExit("Usage: build_english_pack.py EXPORT_DIR OUTPUT_DIR")
    prepare(Path(sys.argv[1]), Path(sys.argv[2]))
