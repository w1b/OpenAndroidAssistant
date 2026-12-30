#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Convert the released Paradee 1.3 fp32 ONNX file into the single mmap-able weights file of this engine.

usage: convert.py paradee.onnx out.prd [--float] [--voices 0,1,2,3]

Everything that depends only on the voice (AdaIN gains, style inputs of the LSTMs) is folded into per-voice tables, so
the engine never sees a style vector. Weight matrices become int8, one scale per output, in the panel layout the int8
kernels read straight from the mapped file. --float keeps fp32 matrices instead: only for checking the engine.

File: 'PRDE', u32 version, u32 tensor count, u32 voices, then per tensor {char name[40]; u32 type, n0, n1, pad; u64 offset,
bytes}, then the data, every tensor 64-byte aligned. Types: 0 f32, 1 f16, 2 int8 panels (see pack8), 3 int8 recurrent."""
import sys, struct, argparse, numpy as np, onnx
from onnx import numpy_helper

F32, F16, I8P, I8R, I32 = range(5)
ap = argparse.ArgumentParser(); ap.add_argument("onnx"); ap.add_argument("out"); ap.add_argument("--float", action="store_true")
ap.add_argument("--voices", default="0,1,2,3,4,5,6,7"); A = ap.parse_args()
voices = [int(v) for v in A.voices.split(",")]; NV = len(voices)
g = onnx.load(A.onnx).graph
W = {i.name: numpy_helper.to_array(i) for i in g.initializer}
by_out = {o: n for n in g.node for o in n.output}
tensors = []

def add(name, a, typ=F32):
    a = np.ascontiguousarray(a, dtype={F32: np.float32, F16: np.float16, I8P: np.int8, I8R: np.int8, I32: np.int32}[typ])
    n0 = a.shape[0] if a.ndim else 1; n1 = int(a.size // max(n0, 1)); tensors.append((name, typ, n0, n1, a.tobytes()))

def matmul_weight(bias):
    """[in, out] matrix of the MatMul whose result is added to the named bias (torch.onnx renames the matrices)."""
    for n in g.node:
        if n.op_type == "Add" and bias in n.input:
            return W[by_out[[i for i in n.input if i != bias][0]].input[1]]
    raise KeyError(bias)

def pack8(q):
    """int8 [out, in] -> panels of 8 outputs; inside a panel, groups of 8 inputs, each group 8 outputs x 8 inputs.
    One 16-byte register then holds two outputs x eight inputs, which is what smmla wants."""
    o, i = q.shape; O, I = -(-o // 8) * 8, -(-i // 8) * 8; p = np.zeros((O, I), np.int8); p[:o, :i] = q
    return p.reshape(O // 8, 8, I // 8, 8).transpose(0, 2, 1, 3)

def packr(q):
    """int8 [out, in] -> panels of 48 outputs; inside a panel, groups of 4 inputs, each group 48 outputs x 4 inputs (sdot)."""
    o, i = q.shape; O, I = -(-o // 48) * 48, -(-i // 4) * 4; p = np.zeros((O, I), np.int8); p[:o, :i] = q
    return p.reshape(O // 48, 48, I // 4, 4).transpose(0, 2, 1, 3)

def quant(w):
    """Symmetric int8 per row; the scale is searched a little below max/127 for the least squared error."""
    m = np.abs(w).max(1); m[m == 0] = 1; best = None; err = np.full(len(w), np.inf); s = m / 127
    for f in np.linspace(0.7, 1.0, 31):
        c = m * f / 127; q = np.clip(np.round(w / c[:, None]), -127, 127); e = ((q * c[:, None] - w) ** 2).sum(1)
        b = e < err; err[b] = e[b]; s[b] = c[b]
    # The kernels need every integer sum to stay below 2^22, so the magnitudes of a row may add up to at most 2^15 (inputs reach 128).
    s = np.maximum(s, np.abs(w).sum(1) / 32700); q = np.clip(np.round(w / s[:, None]), -127, 127).astype(np.int8)
    assert np.abs(q.astype(np.int32)).sum(1).max() < 32768; return q, s

def pad8(v): return np.concatenate([v, np.zeros(-len(v) % 8, v.dtype)])

def linear(name, w, b=None, post=None):
    """w [out, in]. post: a gain per output applied to the result (folded into scale and bias)."""
    w = w.astype(np.float64); b = np.zeros(len(w)) if b is None else b.astype(np.float64)
    if post is not None: b = b * post
    if A.float:
        add(name + ".w", w if post is None else w * post[:, None])
        add(name + ".s", np.ones(len(pad8(b)))); add(name + ".z", np.zeros(len(pad8(b))))
    else:
        q, s = quant(w); add(name + ".w", pack8(q), I8P)
        add(name + ".s", pad8(s if post is None else s * post)); add(name + ".z", pad8(q.astype(np.int32).sum(1)))
    add(name + ".b", pad8(b))

def conv(name, w, b, split=None):
    """[out, in, k] -> matrix over k consecutive frames of a [time, channel] array."""
    linear(name, w.transpose(0, 2, 1).reshape(w.shape[0], -1), b)

def lstm(name, node_prefix, style=None):
    """Bidirectional ONNX LSTM (gate order i, o, f, c). Both directions' input matrices are one 2*4H-row matrix. The style
    part of the input is constant over time, so it moves into a bias per voice."""
    n = [n for n in g.node if n.op_type == "LSTM" and n.output[0].startswith(node_prefix + "/")][0]
    w, r, b = (W[x] for x in n.input[1:4]); H = r.shape[2]; b = b[:, :4 * H] + b[:, 4 * H:]
    ni = w.shape[2] - (style.shape[1] if style is not None else 0)
    linear(name + ".x", w[:, :, :ni].reshape(8 * H, ni))
    bias = b.reshape(1, -1).repeat(NV, 0) + (style @ w[:, :, ni:].reshape(8 * H, -1).T if style is not None else 0)
    add(name + ".vb", bias)
    for d in range(2):
        if A.float: add(f"{name}.r{d}", r[d]); add(f"{name}.r{d}s", np.ones(4 * H))
        else: q, s = quant(r[d].astype(np.float64)); add(f"{name}.r{d}", packr(q), I8R); add(f"{name}.r{d}s", s)

def adain(name, key, style):
    """(1 + gamma) * (w * norm + b) + beta  ->  a * norm + c, tables [voice, channels]."""
    h = style @ W[key + ".fc.weight"].T + W[key + ".fc.bias"]; C = h.shape[1] // 2; gamma, beta = h[:, :C], h[:, C:]
    w, b = W.get(key + ".norm.weight", np.ones(C)), W.get(key + ".norm.bias", np.zeros(C))
    add(name + ".a", (1 + gamma) * w); add(name + ".c", (1 + gamma) * b + beta)

sT, sD = W["ts.style"][voices].astype(np.float64), W["vd.style"][voices].astype(np.float64)

# --- text side: ALBERT (one shared layer), duration encoder, text encoder
E, L = "ts.bert.embeddings.", "ts.bert.encoder.albert_layer_groups.0.albert_layers.0."
add("alb.tok", W[E + "word_embeddings.weight"], F16)
add("alb.pos", W[E + "position_embeddings.weight"] + W[E + "token_type_embeddings.weight"][0], F16)
add("alb.lne.a", W[E + "LayerNorm.weight"]); add("alb.lne.c", W[E + "LayerNorm.bias"])
def mm(name, bias, **k): linear(name, matmul_weight(bias).T, W[bias], **k)
mm("alb.map", "ts.bert.encoder.embedding_hidden_mapping_in.bias")
qkv = [L + f"attention.{x}.bias" for x in ("query", "key", "value")]
linear("alb.qkv", np.concatenate([matmul_weight(b).T for b in qkv]), np.concatenate([W[b] for b in qkv]))
mm("alb.o", L + "attention.dense.bias"); mm("alb.f1", L + "ffn.bias"); mm("alb.f2", L + "ffn_output.bias")
for a, b in (("alb.ln1", L + "attention.LayerNorm"), ("alb.ln2", L + "full_layer_layer_norm")): add(a + ".a", W[b + ".weight"]); add(a + ".c", W[b + ".bias"])
mm("benc", "ts.bert_encoder.bias")
for i in range(3): lstm(f"dur{i}", f"/lstms.{2 * i}", sT); adain(f"dur{i}.ln", f"ts.predictor.text_encoder.lstms.{2 * i + 1}", sT)
lstm("dur3", "/lstm", sT); mm("dur.proj", "ts.predictor.duration_proj.linear_layer.bias")
add("te.tok", W["ts.text_encoder.embedding.weight"], F16)
for i in range(3):
    c = f"ts.text_encoder.cnn.{i}."; conv(f"te.c{i}", W[c + "0.weight"], W[c + "0.bias"]); add(f"te.ln{i}.a", W[c + "1.gamma"]); add(f"te.ln{i}.c", W[c + "1.beta"])
lstm("te.lstm", "/lstm_1"); mm("asr0", "ts.asr_proj.0.bias"); mm("asr2", "ts.asr_proj.2.bias")

# --- pitch and loudness
def pool(name, key): w = W[key + ".weight"][:, 0]; add(name + ".w", w.T); add(name + ".b", W[key + ".bias"])   # [3, C]
lstm("pros", "/shared" if any(n.op_type == "LSTM" and n.output[0].startswith("/shared/") for n in g.node) else "/lstm_2", sT)
for p in ("F0", "N"):
    for i in range(3):
        k, n = f"ts.predictor.{p}.{i}.", f"{p}{i}."
        adain(n + "n1", k + "norm1", sT); adain(n + "n2", k + "norm2", sT)
        conv(n + "c1", W[k + "conv1.weight"], W[k + "conv1.bias"]); conv(n + "c2", W[k + "conv2.weight"], W[k + "conv2.bias"])
        if k + "conv1x1.weight" in W: conv(n + "sc", W[k + "conv1x1.weight"], None)
        if k + "pool.weight" in W: pool(n + "pool", k + "pool")
    add(p + ".proj", np.append(W[f"ts.predictor.{p}_proj.weight"].reshape(-1), W[f"ts.predictor.{p}_proj.bias"]))

# --- decoder trunk. The two curve channels (F0, N) are not normalised like the rest, so they get small float matrices of
# their own wherever they enter un-normalised, or where the other channels are computed once per token instead of per frame.
for p in ("F0", "N"): add(f"dec.{p}", np.append(W[f"vd.{p}_conv.weight"].reshape(-1), W[f"vd.{p}_conv.bias"]))
conv("dec.asr", W["vd.asr_res.0.weight"], W["vd.asr_res.0.bias"])
k = "vd.encode."; w = W[k + "conv1.weight"]; adain("enc.n1", k + "norm1", sD); adain("enc.n2", k + "norm2", sD)
linear("enc.c1", w[:, :512].transpose(2, 0, 1).reshape(-1, 512))                 # [3 taps * 256, 512], applied per token
add("enc.c1f", w[:, 512:].transpose(2, 1, 0).reshape(6, -1)); add("enc.c1b", W[k + "conv1.bias"])   # [3 taps * 2 curves, 256]
conv("enc.c2", W[k + "conv2.weight"], W[k + "conv2.bias"]); w = W[k + "conv1x1.weight"][:, :, 0]; linear("enc.sc", w[:, :512]); add("enc.scf", w[:, 512:].T)
for i in range(4):
    k, n = f"vd.decode.{i}.", f"dec{i}."; adain(n + "n1", k + "norm1", sD); adain(n + "n2", k + "norm2", sD)
    conv(n + "c1", W[k + "conv1.weight"], W[k + "conv1.bias"]); conv(n + "c2", W[k + "conv2.weight"], W[k + "conv2.bias"])
    w = W[k + "conv1x1.weight"][:, :, 0]; linear(n + "sc", w[:, :320]); add(n + "scf", w[:, 320:].T)
    if k + "pool.weight" in W: pool(n + "pool", k + "pool")

# --- source-filter head
h = "vd.head."; conv("head.inp", W[h + "inp.weight"], W[h + "inp.bias"])
for a in ("norm0", "norm1"): add(f"head.{a}.a", W[f"{h}{a}.weight"]); add(f"head.{a}.c", W[f"{h}{a}.bias"])
for i in range(4):
    b, n = f"{h}blocks.{i}.", f"head{i}."; add(n + "dw.w", W[b + "dw.weight"][:, 0].T); add(n + "dw.b", W[b + "dw.bias"])
    add(n + "n.a", W[b + "norm.weight"]); add(n + "n.c", W[b + "norm.bias"]); mm(n + "p1", b + "pw1.bias"); mm(n + "p2", b + "pw2.bias", post=W[b + "gamma"].astype(np.float64))
mm("head.out", h + "out.bias"); mm("head.outb", h + "out_b.bias")

head = struct.pack("<4sIII", b"PRDE", 1, len(tensors), NV); off = -(-(len(head) + 72 * len(tensors)) // 64) * 64; table, blobs = [], []
for name, typ, n0, n1, raw in tensors:
    assert len(name) < 40; table.append(struct.pack("<40sIIIIQQ", name.encode(), typ, n0, n1, 0, off, len(raw))); blobs.append((off, raw)); off = -(-(off + len(raw)) // 64) * 64
with open(A.out, "wb") as f:
    f.write(head + b"".join(table))
    for o, raw in blobs: f.write(b"\0" * (o - f.tell())); f.write(raw)
    f.write(b"\0" * (off - f.tell()))
print(f"{A.out}: {off / 1e6:.2f} MB, {len(tensors)} tensors, {NV} voices")
