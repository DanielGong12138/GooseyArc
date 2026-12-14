# SPDX-License-Identifier: GPL-3.0-only
"""Build GooseyArc's BPE table from the pinned M2M100 release."""
import hashlib
import json
from pathlib import Path
import struct
import sys

LANGS = ('en', 'ja', 'es', 'zh')


def varint(data, pos):
    value = 0
    for shift in range(0, 70, 7):
        byte = data[pos]
        pos += 1
        value |= (byte & 127) << shift
        if not byte & 128:
            return value, pos
    raise ValueError('invalid varint')


def fields(data):
    pos = 0
    while pos < len(data):
        tag, pos = varint(data, pos)
        fmt = tag & 7
        if fmt == 0:
            value, pos = varint(data, pos)
        elif fmt == 2:
            size, pos = varint(data, pos)
            value = data[pos:pos+size]
            pos += size
        elif fmt == 5:
            value, = struct.unpack_from('<f', data, pos)
            pos += 4
        else:
            raise ValueError('unsupported field')
        yield tag >> 3, value


def load(folder):
    origin = json.loads(Path(__file__).with_name('model-origin.json').read_bytes())

    def read(name):
        raw = (folder / name).read_bytes()
        if hashlib.sha256(raw).hexdigest() != origin['source'][name]['sha256']:
            raise ValueError('unapproved upstream ' + name)
        return raw

    vocab = json.loads(read('vocab.json'))
    special = json.loads(read('special_tokens_map.json'))['additional_special_tokens']
    langs = {s: len(vocab) + special.index('__' + s + '__') for s in LANGS}
    scores = {}
    for tag, data in fields(read('sentencepiece.bpe.model')):
        if tag == 1:
            piece = dict(fields(data))
            if piece.get(3, 1) == 1:
                scores[piece[1].decode()] = piece[2]
    return vocab, scores, langs


def export(folder, path):
    vocab, scores, langs = load(folder)
    # Keep intermediate BPE merges even if they map to UNK in the final vocabulary.
    tokens = sorted(vocab, key=vocab.get) + sorted(scores.keys() - vocab.keys())
    with path.open('wb') as out:
        out.write(struct.pack('>4s6I', b'GAB1', len(vocab), len(tokens), *langs.values()))
        for token in tokens:
            data = token.encode()
            out.write(struct.pack('>fH', scores.get(token, float('-inf')), len(data)))
            out.write(data)


if __name__ == '__main__':
    export(Path(sys.argv[1]), Path(sys.argv[2]))
