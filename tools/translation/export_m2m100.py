#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Convert only facebook/m2m100_418M 55c2e61bbf05dfb8d7abccdc3fae6fc8512fd636.
No torch, pickle loading, object reconstruction, network, or remote code.
Python >=3.8 and NumPy. Output GAM2M1 with shared embeddings and F32 row scales.
"""
import argparse
import hashlib
import pickletools
from pathlib import Path
import struct
import zipfile
import numpy as np

SOURCE = "d907ea45e4e4b9db163382a6674f6218b3c59566fe06d77f4055c208b4e87ed1"
INDEX = "01cf403d9254a01b8fa23950bb1f1be02125926b6fc1861f5a2381559dce102c"
HEADER = struct.Struct("<8s14I")
ENTRY = struct.Struct("<96s4I2Q")


def require(condition, reason):
    if not condition:
        raise ValueError(reason)


def sha(f):
    h = hashlib.sha256()
    for part in iter(lambda: f.read(1024 * 1024), b""):
        h.update(part)
    return h.hexdigest()


def tensors(z):
    # This one hash-pinned index has one fixed record pattern per rank.
    # Read only plain string and integer literals. No opcode is executed.
    raw = z.read("archive/data.pkl")
    require(hashlib.sha256(raw).hexdigest() == INDEX, "unexpected tensor index")
    records = {}
    fields = []
    for op, value, _ in pickletools.genops(raw):
        if op.name == "BINUNICODE" and value not in ("cpu", "storage"):
            if "." in value:
                require(value not in records, "duplicate tensor")
                fields = records[value] = []
            else:
                require(value.isdecimal(), "invalid storage id")
                fields.append(value)
        elif op.name in ("BININT", "BININT1", "BININT2"):
            fields.append(value)
    require(len(records) == 512, "unexpected tensor count")
    shared = records["model.shared.weight"]
    for key in ("model.encoder.embed_tokens.weight", "model.decoder.embed_tokens.weight", "lm_head.weight"):
        require(records.pop(key) == shared, "untied vocabulary")
    for name, fields in records.items():
        store, count, off, *dims = fields
        if len(dims) == 2:
            rows, cols = 1, dims[0]
            require(dims[1] == 1, "invalid vector stride")
            dtype = 1
        else:
            rows, cols, stride, step = dims
            require((stride, step) == (cols, 1), "invalid matrix stride")
            dtype = 1 if "embed_positions" in name else 2
        key = "archive/data/" + store
        info = z.getinfo(key)
        require(off == 0 and rows * cols == count and info.file_size == count * 4, "invalid bounds")
        require(info.compress_type == zipfile.ZIP_STORED and len(name.encode("ascii")) < 96, "invalid entry")
        yield name, key, rows, cols, dtype


def aligned(n):
    return (n + 63) & ~63


def export(source, target):
    with source.open("rb") as src:
        require(sha(src) == SOURCE, "unexpected source SHA-256")
        src.seek(0)
        with zipfile.ZipFile(src) as z:
            items = list(tensors(z))
            require(len(set(z.namelist())) == len(z.namelist()) == 511, "unexpected ZIP")
            require(len({x[1] for x in items}) == 509, "unexpected aliasing")
            temp = target.with_name(target.name + ".tmp")
            with temp.open("xb") as out:
                out.write(HEADER.pack(b"GAM2M1\0\0", 1, len(items), 128112, 1024, 16,
                                      12, 12, 4096, 1, 0, 2, 1024, 0, 0))
                cursor = HEADER.size + ENTRY.size * len(items)
                for name, _, rows, cols, dtype in items:
                    scales = aligned(cursor + rows * cols) if dtype == 2 else 0
                    out.write(ENTRY.pack(name.encode("ascii"), dtype, rows, cols, 0, cursor, scales))
                    cursor = aligned((scales + rows * 4) if scales else (cursor + rows * cols * 4))
                for name, key, rows, cols, dtype in items:
                    with z.open(key) as data:
                        if dtype == 1:
                            raw = data.read()
                            require(np.isfinite(np.frombuffer(raw, "<f4")).all(), "invalid F32 tensor")
                            out.write(raw)
                        else:
                            scales = np.empty(rows, dtype="<f4")
                            for start in range(0, rows, 256):
                                stop = min(rows, start + 256)
                                chunk = data.read((stop - start) * cols * 4)
                                x = np.frombuffer(chunk, "<f4").reshape(-1, cols)
                                scale = np.abs(x).max(axis=1) / np.float32(127)
                                require(np.isfinite(scale).all(), "invalid scale")
                                scale[scale == 0] = 1
                                scales[start:stop] = scale
                                q = np.rint(x / scale[:, None])
                                require(np.max(np.abs(q)) <= 127, "out of range")
                                out.write(q.astype("i1").tobytes())
                            out.write(bytes((-out.tell()) % 64))
                            out.write(scales.tobytes())
                        out.write(bytes((-out.tell()) % 64))
                require(out.tell() == cursor, "length mismatch")
    temp.replace(target)
    with target.open("rb") as f:
        print("GAM2M1", len(items), cursor, sha(f))


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("source", type=Path, help="Pinned pytorch_model.bin")
    cli.add_argument("target", type=Path, help="New output file")
    opts = cli.parse_args()
    require(not opts.target.exists(), "target already exists")
    export(opts.source, opts.target)
