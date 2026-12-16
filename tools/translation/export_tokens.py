# SPDX-License-Identifier: GPL-3.0-only
"""Pinned offline OPUS en-zh tokenizer. Run with python -I export_tokens.py SOURCE_DIR OUTPUT_FILE.
Marian vocab IDs are different from the SPM indices. No pickle, remote code or downloads.
"""
import hashlib
import json
from pathlib import Path
import struct
import sys


# Use the project's own protobuf field reader, after verifying the upstream bytes.
sys.path.insert(0, str(Path(__file__).resolve().parent))
from export_vocab import fields

REV = '408d9bc410a388e1d9aef112a2daba955b945255'
SHA = {
    'README.md': '83eee2a6598751f746a057e10d5c9dfd71d6b0cf0146f9e6c1bb3ebd6e90959b',
    'source.spm': '5775ddc9e3ff2fae91554da56468ad35ff56edaba870fea74447bc7234bfdaa8',
    'target.spm': '81dc94efa84e4025ef38d25d5d07429fe41e3eb29d44003f1db6fe98487b0052',
    'vocab.json': 'f1832ca38f7aa158b9a944ff583e4901e6b37d9d4ad9241f03838e636e9cfb03',
}
SPACE = '\u2581'
LANG, EOS, UNK, PAD = 5, 0, 1, 65000
ZH_EN_SHA = {
    'README.md': '7f4b7f90672cd55b85b213bbe21f4b2d0c92327e885734b7e86b019feb145a6b',
    'source.spm': 'e27a3a1b539f4959ec72ea60e453f49156289f95d4e6000b29332efc45616203',
    'target.spm': '6a881f4717cd7265f53fea54fd3dc689c767c05338fac7a4590f3088cb2d7855',
    'vocab.json': 'c0f79ee4c413ccb24cd808a0c727eec85b2130f23c82802cc1caeb07b5f0d458',
}


def load(source, *, zh_en=False):
    pins = ZH_EN_SHA if zh_en else SHA
    def read(name):
        data = (source / name).read_bytes()
        if hashlib.sha256(data).hexdigest() != pins[name]:
            raise ValueError('wrong revision: ' + name)
        return data

    read('README.md')
    vocab = json.loads(read('vocab.json'))
    if sorted(vocab.values()) != list(range(PAD + 1)) or [
        vocab[t] for t in ('</s>', '<unk>', '<pad>')
    ] != [EOS, UNK, PAD]:
        raise ValueError('wrong vocab')
    # The reverse model has only one target language. Token 5 is punctuation.
    if zh_en:
        if vocab.get('.') != 5 or '>>cmn_Hans<<' in vocab:
            raise ValueError('unexpected target prefix for English')
    elif vocab.get('>>cmn_Hans<<') != LANG:
        raise ValueError('wrong target language')
    def spm(name):
        proto = list(fields(read(name)))
        trainer = dict(fields(dict(proto)[2]))
        norm = dict(fields(dict(proto)[3]))
        if trainer[3] != 1 or norm[1] != b'nmt_nfkc' or norm[3] != 1 or norm[4] != 1:
            raise ValueError('expected Unigram with nmt_nfkc')
        scores = {}
        for key, row in proto:
            if key == 1:
                p = dict(fields(row))
                if p.get(3, 1) == 1:
                    scores[p[1].decode()] = p[2]
        if len(scores) != 31997:
            raise ValueError(name)
        return scores, norm[2]
    scores, norm = spm('source.spm')
    target, target_norm = spm('target.spm')
    if target_norm != norm or SPACE not in target:
        raise ValueError('target whitespace')
    return vocab, scores, norm


def export(vocab, scores, norm, path):
    tokens = sorted(vocab, key=vocab.get) + sorted(scores.keys()-vocab.keys())
    # GAO1 big-endian counts. Normalizer bytes are the original little-endian SPM payload.
    table = bytearray(struct.pack('>4s3I', b'GAO1', len(vocab), len(tokens), len(norm)))
    table.extend(norm)
    for token in tokens:
        raw = token.encode()
        table.extend(struct.pack('>fB', scores.get(token, float('-inf')), len(raw)))
        table.extend(raw)
    with path.open("xb") as f:
        f.write(table)
    print('tokens.gam', len(table), hashlib.sha256(table).hexdigest())


if __name__ == '__main__':
    export(*load(Path(sys.argv[1])), Path(sys.argv[2]))
