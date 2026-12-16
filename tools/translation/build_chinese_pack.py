# SPDX-License-Identifier: GPL-3.0-only
"""Offline Chinese -> English OPUS conversion. Run with Python -IB and a fresh output directory."""
import argparse
from hashlib import sha256
from io import BytesIO
import json
from pathlib import Path
import sys
from zipfile import ZIP_STORED, ZipFile, ZipInfo

ROOT = Path(__file__).resolve().parent
NAME = "GooseyArc-zh-en.zip"
ORIGIN_SHA256 = "f5db9c05d8fda6a54b6a9d6d0d935581ea04b5ff87c0c9fbdd0bbd1be21ceaad"


def origin():
    data = (ROOT / "opus-zh-en-origin.json").read_bytes().replace(b"\r\n", b"\n")
    if sha256(data).hexdigest() != ORIGIN_SHA256:
        raise ValueError("Unexpected Chinese model revision or manifest")
    return json.loads(data)


def checked(name, data, pin):
    if len(data) != pin["bytes"] or sha256(data).hexdigest() != pin["sha256"]:
        raise ValueError("Unexpected size or SHA-256 for " + name)
    return data


def documents(source, meta):
    docs = {}
    for name, field in (("NOTICE.txt", "notice"), ("LICENSE.txt", "license_text")):
        pin = meta[field]
        raw = (ROOT / pin["file"]).read_bytes().replace(b"\r\n", b"\n")
        docs[name] = checked(name, raw, pin)
    # Preserve the exact upstream bytes, including markdown whitespace and notices.
    docs["MODEL-CARD.md"] = checked("README.md", (source / "README.md").read_bytes(),
                                    meta["inputs"]["README.md"])
    return docs


def package(exports, docs, meta):
    artifact = BytesIO()
    with ZipFile(artifact, "w", compression=ZIP_STORED) as archive:
        for name in ("weights-opus.gam", "tokens.gam"):
            pin = meta["outputs"][name]
            data = checked(name, (exports / name).read_bytes(), pin)
            entry = ZipInfo("translation/zh-en/" + name)
            entry.create_system = 3
            archive.writestr(entry, data)
            offset = entry.header_offset + len(entry.FileHeader())
            if offset != pin["offset"]:
                raise ValueError("Unexpected archive offset for " + name)
            print(name, "offset", offset, "bytes", len(data))
        for name, data in docs.items():
            entry = ZipInfo(name)
            entry.create_system = 3
            archive.writestr(entry, data)
    return checked(NAME, artifact.getvalue(), meta["local_pack"])


def build(source, destination, exports=None):
    meta = origin()
    docs = documents(source, meta)
    destination.mkdir(parents=True, exist_ok=False)
    if exports is None:
        # Load only the project's installed exporters. No imports from source or destination.
        sys.path.insert(0, str(ROOT))
        import export_opus
        import export_tokens
        exports = destination
        tokens = export_tokens.load(source, zh_en=True)
        export_opus.export(source / "pytorch_model.bin", exports / "weights-opus.gam", zh_en=True)
        export_tokens.export(*tokens, exports / "tokens.gam")
    data = package(exports, docs, meta)
    with (destination / NAME).open("xb") as stream:
        stream.write(data)
    return destination / NAME


def verify(path):
    pin = origin()["local_pack"]
    if path.stat().st_size != pin["bytes"]:
        raise ValueError("Unexpected package length")
    checked(NAME, path.read_bytes(), pin)
    print(NAME, pin["bytes"], pin["sha256"])


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    commands = cli.add_subparsers(dest="command", required=True)
    make = commands.add_parser("build", help="Convert and package the pinned model")
    make.add_argument("source", type=Path)
    make.add_argument("destination", type=Path, help="New directory outside the checkout")
    make.add_argument("--exports", type=Path, help="Reuse both verified GAMs without conversion")
    commands.add_parser("verify", help="Check an existing package offline").add_argument("archive", type=Path)
    args = cli.parse_args()
    if args.command == "verify":
        verify(args.archive)
    else:
        verify(build(args.source, args.destination, args.exports))
