#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Export the exact Helsinki-NLP/opus-mt-en-zh 408d9bc410a388e1d9aef112a2daba955b945255 checkpoint.
Only inspect literal tokens in the pinned legacy torch index; no unpickling or dynamic imports.
"""
import argparse
import hashlib
import io
from pathlib import Path
import pickletools
import struct

import numpy as np

SOURCE = "69a1d6ec829cee349360b3b677ac0aa99a7d88822d1a6578370029efffdca3f5"
INDEX = "d13ae686b05e14118f67c048bdd928fc1d145e5c601317236f1d25283de90d0f"
CONFIG = "bcae8ed74fed77fb51c58462b62397fee6b1a1a34aece79183a0dd02ad329e71"
HEADER = struct.Struct("<8s14I")
ENTRY = struct.Struct("<96s4I2Q")


def require(ok, why):
    if not ok:
        raise ValueError(why)


def sha(stream):
    h = hashlib.sha256()
    for part in iter(lambda: stream.read(1024 * 1024), b""):
        h.update(part)
    return h.hexdigest()


def expected_shapes():
    dims = {"final_logits_bias": (1, 65001), "model.shared.weight": (65001, 512)}
    for side in ("encoder", "decoder"):
        dims[f"model.{side}.embed_tokens.weight"] = (65001, 512)
        dims[f"model.{side}.embed_positions.weight"] = (512, 512)
        for layer in range(6):
            name = f"model.{side}.layers.{layer}."
            for att in (["self_attn", "encoder_attn"] if side == "decoder" else ["self_attn"]):
                for proj in ("k_proj", "v_proj", "q_proj", "out_proj"):
                    dims[name + att + "." + proj + ".weight"] = (512, 512)
                    dims[name + att + "." + proj + ".bias"] = (512,)
                for k in ("weight", "bias"):
                    dims[name + att + "_layer_norm." + k] = (512,)
            dims[name + "fc1.weight"] = (2048, 512)
            dims[name + "fc1.bias"] = (2048,)
            dims[name + "fc2.weight"] = (512, 2048)
            dims[name + "fc2.bias"] = (512,)
            dims[name + "final_layer_norm.weight"] = (512,)
            dims[name + "final_layer_norm.bias"] = (512,)
    return dims


def tensors(src, index_sha256=INDEX):
    raw = src.read(51773)
    require(hashlib.sha256(raw).hexdigest() == index_sha256, "unexpected legacy index")
    index = io.BytesIO(raw)
    # The first three streams are fixed protocol metadata. pickletools.genops only
    # scans the bytes. In particular no GLOBAL, REDUCE or BUILD is executed.
    for _ in range(3):
        for _token in pickletools.genops(index):
            pass
    expected = expected_shapes()
    records = {}
    for op, value, _ in pickletools.genops(index):
        if op.name == "SETITEMS":
            break
        if op.name == "BINUNICODE" and value not in ("storage", "cpu"):
            if value.isdecimal():
                fields.append(value)
            else:
                require(value in expected and value not in records, "unrecognized tensor")
                fields = records[value] = []
        elif op.name in ("BININT", "BININT1", "BININT2"):
            fields.append(value)
    require(records.keys() == expected.keys(), "incomplete tensor set")
    index.seek(46386)
    offsets = {}
    for op, name, _ in pickletools.genops(index):
        if op.name != "BINUNICODE":
            continue
        require(name.isdecimal() and name not in offsets, "storage key")
        count, = struct.unpack("<Q", src.read(8))
        require(0 < count <= 65001 * 512, "storage length")
        offsets[name] = (src.tell(), count)
        src.seek(count * 4, 1)
    require(len(offsets) == 256 and src.tell() == 312087009, "invalid storage extent")
    require({r[0] for r in records.values()} == offsets.keys(), "unreferenced storage")
    for name, (store, count, offset, *layout) in records.items():
        shape = expected[name]
        rows, cols = (1, shape[0]) if len(shape) == 1 else shape
        stride = (1,) if len(shape) == 1 else (cols, 1)
        require(layout == list(shape + stride) and offset == 0 and
                count == offsets[store][1] == rows * cols, "shape mismatch: " + name)
    for side in ("encoder", "decoder"):
        require(records.pop(f"model.{side}.embed_tokens.weight") == records["model.shared.weight"],
                "embeddings not tied")
    tables = []
    for side in ("encoder", "decoder"):
        item = records.pop(f"model.{side}.embed_positions.weight")
        src.seek(offsets[item[0]][0])
        tables.append(src.read(512 * 512 * 4))
    require(tables[0] == tables[1], "position mismatch")
    records["model.positions.weight"] = item
    expected["model.positions.weight"] = (512, 512)
    require(len(records) == 255 and len({x[0] for x in records.values()}) == 255, "storage alias")
    for name, record in records.items():
        shape = expected[name]
        rows, cols = (1, shape[0]) if len(shape) == 1 else shape
        dtype = 1 if rows == 1 or name == "model.positions.weight" else 2
        yield name, offsets[record[0]][0], rows, cols, dtype


def aligned(n):
    return (n + 63) & ~63


def export(source, target, *, zh_en=False):
    source_sha, index_sha, config_sha = SOURCE, INDEX, CONFIG
    if zh_en:
        # The pinned Chinese -> English checkpoint uses the same tensor layout.
        source_sha = "9d8ceb91d103ef89400c9d9d62328b4858743cf8924878aee3b8afc594242ce0"
        index_sha = "a1d015e9b779c0113634739f856d577c03fa9679ac0d9906a2209650aeb80193"
        config_sha = "d84104da12fa90da59acf5f0ed30428e43cc92574ad4b9dfa88f29eeeb2b0eb0"
    require(not target.exists(), "target already exists")
    require(hashlib.sha256(source.with_name("config.json").read_bytes()).hexdigest() == config_sha, "config")
    with source.open("rb") as src:
        require(sha(src) == source_sha, "unexpected checkpoint SHA-256")
        src.seek(0)
        entries = list(tensors(src, index_sha))
        temp = target.with_name(target.name + ".tmp")
        with temp.open("xb") as out:
            out.write(HEADER.pack(b"GAOPUS1\0", 1, len(entries), 65001, 512, 8, 6, 6, 2048,
                                  65000, 0, 0, 512, 0, 0))
            cursor = HEADER.size + ENTRY.size * len(entries)
            for name, _, rows, cols, dtype in entries:
                scales = aligned(cursor + rows * cols) if dtype == 2 else 0
                out.write(ENTRY.pack(name.encode("ascii"), dtype, rows, cols, 0, cursor, scales))
                cursor = aligned(scales + rows * 4 if scales else cursor + rows * cols * 4)
            for name, position, rows, cols, dtype in entries:
                src.seek(position)
                if dtype == 1:
                    raw = src.read(rows * cols * 4)
                    require(len(raw) == rows * cols * 4 and np.isfinite(np.frombuffer(raw, "<f4")).all(),
                            "nonfinite table: " + name)
                    out.write(raw)
                else:
                    scales = np.empty(rows, dtype="<f4")
                    for first in range(0, rows, 256):
                        end = min(rows, first + 256)
                        data = src.read((end - first) * cols * 4)
                        x = np.frombuffer(data, "<f4").reshape(end - first, cols)
                        scale = np.abs(x).max(axis=1) / np.float32(127)
                        require(np.isfinite(scale).all(), "nonfinite scale")
                        scale[scale == 0] = 1
                        scales[first:end] = scale
                        q = np.rint(x / scale[:, None])
                        require(np.abs(q).max() <= 127, "quantization overflow")
                        out.write(q.astype("i1").tobytes())
                    out.write(bytes((-out.tell()) % 64))
                    out.write(scales.tobytes())
                out.write(bytes((-out.tell()) % 64))
            require(out.tell() == cursor, "length mismatch")
    temp.rename(target)
    with target.open("rb") as f:
        print("GAOPUS1", len(entries), cursor, sha(f))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path, help="Pinned pytorch_model.bin next to config.json")
    parser.add_argument("target", type=Path, help="New weights-opus.gam")
    args = parser.parse_args()
    export(args.source, args.target)
