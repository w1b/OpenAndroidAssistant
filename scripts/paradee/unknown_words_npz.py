"""Paradee's unknown-word model (g2p.onnx, int8) -> plain numpy arrays. Run with: uv run --with onnx"""
import onnx,sys,numpy as np
from onnx import numpy_helper as h
g=onnx.load(sys.argv[1]).graph; I={i.name:h.to_array(i) for i in g.initializer}
# MatMulInteger nodes in order: per layer in_proj, out_proj, linear1, linear2; then out
mm=[n for n in g.node if n.op_type=='MatMulInteger']; assert len(mm)==13
names=[f'l{l}.{p}' for l in range(3) for p in('qkv','proj','ff1','ff2')]+['out']; out={}
for n,name in zip(mm,names):
    w=I[n.input[1]]; b=n.input[1][:-len('_quantized')]; assert w.dtype==np.int8
    out[name+'.w'],out[name+'.s'],out[name+'.z']=w,I[b+'_scale'],I[b+'_zero_point']
out['emb.w'],out['emb.s'],out['emb.z']=(I['m.emb.weight_'+k] for k in('quantized','scale','zero_point'))
for k,v in I.items():
    if v.dtype==np.float32 and v.ndim and k.startswith('m.'): out[k[2:]]=v
np.savez(sys.argv[2],**out)
for k,v in out.items(): print(k,v.dtype,v.shape,v if v.ndim==0 else '')
