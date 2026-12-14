# SPDX-License-Identifier: GPL-3.0-only
"""Convert MIT WvdL12/MultilabelBrailleOCR ac4141943cf026c3cba247ec40cf653e349cb995 base_ml_model_v2 to GABRL001."""
from pathlib import Path
import hashlib, pickletools, sys, zipfile
import numpy as np

def verify(condition):
    if not condition: raise ValueError("Unexpected model data")

def load(archive):
    # Use a single known archive. No deserializer, no object loading, no filesystem extraction.

    verify(hashlib.sha256(archive.read_bytes()).hexdigest()=="fe8cea73f874314499eb537eedea91ee1761497232bc519e83122c8f5bb5dd63")
    with zipfile.ZipFile(archive) as z:
        verify(len(z.infolist()) == 14 and sum(i.file_size for i in z.infolist()) < 1000000)
        meta = z.read("model_weights/data.pkl")
        verify(hashlib.sha256(meta).hexdigest()=="94d842cff4fa0e05c5d1c61457de6a5ac06b011051d08e030cbaeb7c2f768379")
        ops = [(op.name,arg) for op,arg,_ in pickletools.genops(meta)]
        verify([arg for op,arg in ops if op=="GLOBAL"]==["collections OrderedDict","torch._utils _rebuild_tensor_v2","torch FloatStorage"])
        layers = {}
        shapes = [(24,3,5,5),(24,24,5,5),(48,24,5,5),(48,48,5,5),(115,1200),(6,115)]
        for n,shape in zip(["conv1","conv2","conv3","conv4","fc1","fc2"],shapes):
            for kind,s in [(".weight",shape),(".bias",(shape[0],))]:
                j = len(layers)
                idx = ops.index(("BINUNICODE",n+kind))
                verify(("BINUNICODE",str(j)) in ops[idx:idx+12])
                nums = [v for k,v in ops[idx:] if k.startswith("BININT")][:2+len(s)*2]
                data = np.frombuffer(z.read("model_weights/data/"+str(j)),dtype="<f4").reshape(s)
                verify(nums==[data.size,0,*s,*[v//4 for v in data.strides]] and np.isfinite(data).all())
                layers[n+kind] = data
    return layers


if __name__ == '__main__':
    if len(sys.argv)!=3:
        raise SystemExit('export_braille.py model_weights.pt braille.gam')
    buf = bytearray(b'GABRL001')
    for name, a in load(Path(sys.argv[1])).items():
        if a.ndim == 4:
            a = a.transpose(2,3,1,0)
        if a.ndim == 2:
            a = a.T
        buf.extend(a.astype('<f4',copy=False).tobytes())
    Path(sys.argv[2]).write_bytes(buf)
    print(len(buf),hashlib.sha256(buf).hexdigest())
