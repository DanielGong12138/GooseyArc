# SPDX-License-Identifier: GPL-3.0-only
"""Validate a GAM2M1 file against its pinned upstream weights in bounded chunks."""
from pathlib import Path
from argparse import ArgumentParser
import sys,struct,json,zipfile
import numpy as np
sys.path.insert(0,str(Path(__file__).resolve().parent))
from export_m2m100 import SOURCE, sha, tensors, require

def audit(source,target):
    with source.open('rb') as src, target.open('rb') as model:
        require(sha(src)==SOURCE, 'source SHA-256')
        src.seek(0)
        z=zipfile.ZipFile(src)
        expected={name:(key,rows,cols,dtype) for name,key,rows,cols,dtype in tensors(z)}
        header=struct.unpack('<8s14I',model.read(64))
        require(header==(b'GAM2M1\x00\x00',1,len(expected),128112,1024,16,12,12,4096,1,0,2,1024,0,0),'header')
        toc=[struct.unpack('<96s4I2Q',model.read(128)) for _ in expected]
        pos=model.tell()
        m,v,count,scale_count=0,0,0,0
        err=0.0
        for name,dtype,rows,cols,zero,data,scales in toc:
            name=name.rstrip(b'\x00').decode('ascii')
            key,r,c,typ=expected.pop(name)
            require((dtype,rows,cols,zero,data)==(typ,r,c,0,pos),'TOC')
            count+=rows*cols
            if dtype==1:
                require(scales==0,'vector scales')
                model.seek(data)
                require(model.read(rows*cols*4)==z.read(key),'FP32 mismatch')
                pos=data+rows*cols*4
                v+=1
            else:
                require(scales==(data+rows*cols+63)//64*64,'scale offset')
                model.seek(scales)
                s=np.frombuffer(model.read(rows*4),'<f4')
                require((s>0).all() and np.isfinite(s).all(),'invalid scale')
                scale_count+=rows
                model.seek(data)
                with z.open(key) as raw:
                    for start in range(0,rows,128):
                        n=min(128,rows-start)
                        x=np.frombuffer(raw.read(n*cols*4),'<f4').reshape(n,cols)
                        q=np.frombuffer(model.read(n*cols),'i1').reshape(n,cols)
                        step=s[start:start+n]
                        peak=np.maximum(x.max(axis=1), -x.min(axis=1))
                        require((step==np.where(peak>0,peak/127,1)).all(),'invalid maximum')
                        require(q.min()>=-127,'forbidden int8 value')
                        ratio=x.astype(np.float64)/step[:,None]-q
                        err=max(err,float(np.abs(ratio).max()))
                pos=scales+rows*4
                m+=1
            pos=(pos+63)//64*64
        require(not expected and err<=0.50001 and pos==target.stat().st_size,'bad length or quantization')
        model.seek(0)
        return dict(source_sha256=SOURCE,file_sha256=sha(model),bytes=pos,tensors=m+v,int8_matrices=m,float32_tensors=v,float32_scales=scale_count,weights=count,max_error_in_steps=err,all_float32_byte_exact=True,all_offsets_aligned=True)

if __name__=='__main__':
    cli=ArgumentParser(description=__doc__)
    cli.add_argument('source',type=Path)
    cli.add_argument('target',type=Path)
    o=cli.parse_args()
    print(json.dumps(audit(o.source,o.target),indent=2))
