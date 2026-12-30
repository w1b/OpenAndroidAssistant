// SPDX-License-Identifier: AGPL-3.0-or-later
// Paradee 1.3 (Apache-2.0, Sahil Mahendrakar; itself distilled from hexgrad's Kokoro-82M, Apache-2.0), written out by hand.
// The structure follows training/scripts/{student,student_decoder,vhead,export_paradee_v1_2}.py of the Paradee repository.
//
// Two parts. durations(), phonemes() and trunk() run once per utterance: the trunk's instance normalisation needs statistics of
// the whole utterance, so it cannot be computed in pieces. speak() then turns the trunk's output (128 numbers per half frame)
// into audio a few frames at a time, and this part gives the same bits however the work is divided.
// Arrays are [time][channel]. A "token" is a phoneme, a "frame" is 600 samples, a "half frame" 300 samples.
#include "engine.h"
#include "profile.h"
#include "qgemm.h"
#include "signal.h"
#include "vmath.h"
#include <memory>
#include <stdexcept>
#include <vector>

namespace PRD_NS {
using prd::Job; using prd::Result; using prd::Tensor; using prd::Weights;

// ---------------------------------------------------------------------------------------------------------------------
// Scratch memory: a stack that grows to the largest utterance seen and is then reused without further allocation.
class Arena {
 public:
  typedef std::unique_ptr<uint8_t[]> Block;
  struct Mark { size_t used, need; };
  template <class T> T* get(size_t n) {
    const size_t bytes = (n * sizeof(T) + 64 + 63) & ~size_t(63);          // 64 spare bytes: kernels may read past the end
    need_ += bytes; peak_ = std::max(peak_, need_);
#if __has_feature(address_sanitizer) || defined(PRD_CHECKED)
    extra_.push_back(Block(new uint8_t[n * sizeof(T) + 64])); return (T*)extra_.back().get();    // one block each, so that overruns are caught
#endif
    if (used_ + bytes <= cap_) { T* p = (T*)(base_ + used_); used_ += bytes; return p; }
    extra_.push_back(Block(new uint8_t[bytes + 64])); return (T*)align64(extra_.back().get());      // underestimated: still correct, only slower
  }
  Mark mark() const { return {used_, need_}; }
  void release(Mark m) { used_ = m.used; need_ = m.need; }
  // Only while nothing is in use: makes room for `bytes`, or for the largest use so far if that is more.
  void reserve(size_t bytes) {
    extra_.clear(); used_ = need_ = 0; bytes = std::max(bytes, peak_);
    if (bytes > cap_) { block_.reset(); cap_ = 0; block_.reset(new uint8_t[bytes + 64]); base_ = align64(block_.get()); cap_ = bytes; }
  }
  void trim() { extra_.clear(); block_.reset(); base_ = nullptr; cap_ = used_ = need_ = peak_ = 0; }
  size_t capacity() const { return cap_; }
 private:
  Block block_; std::vector<Block> extra_; uint8_t* base_ = nullptr;
  size_t cap_ = 0, used_ = 0, need_ = 0, peak_ = 0;
};
struct Scope { Arena& a; Arena::Mark m; explicit Scope(Arena& x) : a(x), m(x.mark()) {} ~Scope() { a.release(m); } };

// ---------------------------------------------------------------------------------------------------------------------
// Weights by layer.
struct Norm { const float *a, *c; int n; };                                  // a * normalised + c; tables hold one row per voice where needed
struct Lstm { Linear x; const float* bias; struct { const int8_t* w; const float *f, *s; } r[2]; };
struct Pool { const float *w, *b; };                                         // depthwise transposed convolution, stride 2
struct ResBlock { int cin, cout; Norm n1, n2; Linear c1, c2, sc; const float* scf; Pool pool; };
struct NextBlock { const float *w, *b; Norm n; Linear p1, p2; };

struct Net {
  const _Float16 *alb_tok, *alb_pos, *te_tok;
  Norm alb_lne, alb_ln1, alb_ln2; Linear alb_map, alb_qkv, alb_o, alb_f1, alb_f2, benc;
  Lstm dur[4]; Norm dur_ln[3]; Linear dur_proj;
  Linear te_c[3]; Norm te_ln[3]; Lstm te_lstm; Linear asr0, asr2;
  Lstm pros; ResBlock pitch[3], loud[3]; const float *pitch_proj, *loud_proj;
  const float *dec_f0, *dec_n; Linear dec_asr;
  Norm enc_n1, enc_n2; Linear enc_c1, enc_c2, enc_sc; const float *enc_c1f, *enc_c1b, *enc_scf; ResBlock dec[4];
  Linear inp, out, outb; Norm norm0, norm1; NextBlock next[4];
};

class Loader {
 public:
  explicit Loader(const Weights& w) : w_(w) {}
  Tensor need(const std::string& n) { const Tensor t = w_.find(n.c_str()); if (t.type < 0) throw std::runtime_error("weights file has no tensor " + n); return t; }
  const float* f32(const std::string& n, size_t count = 0) { const Tensor t = need(n); if (t.type != 0 || (count && t.bytes < 4 * count)) throw std::runtime_error("bad tensor " + n); return (const float*)t.data; }
  const _Float16* f16(const std::string& n, size_t count) { const Tensor t = need(n); if (t.type != 1 || t.bytes < 2 * count) throw std::runtime_error("bad tensor " + n); return (const _Float16*)t.data; }
  Linear linear(const std::string& n, int in, int out) {
    Linear l; l.in = in; l.out = out; const Tensor w = need(n + ".w"); const size_t o8 = round_up(out, 8);
    if (w.type == 2 && w.bytes == o8 * round_up(in, 8)) l.w = (const int8_t*)w.data;
    else if (w.type == 0 && w.bytes == size_t(4) * in * out) l.wf = (const float*)w.data;
    else throw std::runtime_error("bad tensor " + n + ".w");
    l.s = f32(n + ".s", o8); l.b = f32(n + ".b", o8); l.z = f32(n + ".z", o8);
    return l;
  }
  Norm norm(const std::string& n, int c, int rows = 1) { return {f32(n + ".a", size_t(c) * rows), f32(n + ".c", size_t(c) * rows), c}; }
  Lstm lstm(const std::string& n, int in, int voices) {
    Lstm l; l.x = linear(n + ".x", in, 8 * 96); l.bias = f32(n + ".vb", size_t(768) * voices);
    for (int d = 0; d < 2; d++) {
      const std::string k = n + ".r" + char('0' + d); const Tensor t = need(k); l.r[d] = {nullptr, nullptr, f32(k + "s", 384)};
      if (t.bytes < size_t(384) * 96 * (t.type == 0 ? 4 : 1)) throw std::runtime_error("bad tensor " + k);
      if (t.type == 3) l.r[d].w = (const int8_t*)t.data; else l.r[d].f = (const float*)t.data;
    }
    return l;
  }
  ResBlock res(const std::string& n, int cin, int cout, int voices, bool up, int raw = 0) {   // raw: trailing input channels the shortcut takes in float
    ResBlock b{cin, cout, norm(n + "n1", cin, voices), norm(n + "n2", cout, voices), linear(n + "c1", 3 * cin, cout), linear(n + "c2", 3 * cout, cout), {}, nullptr, {}};
    if (cin != cout) b.sc = linear(n + "sc", cin - raw, cout);
    if (raw) b.scf = f32(n + "scf", size_t(raw) * cout);
    if (up) b.pool = {f32(n + "pool.w", size_t(3) * cin), f32(n + "pool.b", cin)};
    return b;
  }
 private:
  const Weights& w_;
};

static Net load_net(const Weights& w) {
  Loader L(w); Net n{}; const int V = w.voices();
  n.alb_tok = L.f16("alb.tok", 178 * 128); n.alb_pos = L.f16("alb.pos", 512 * 128); n.te_tok = L.f16("te.tok", 178 * 192);
  n.alb_lne = L.norm("alb.lne", 128); n.alb_ln1 = L.norm("alb.ln1", 256); n.alb_ln2 = L.norm("alb.ln2", 256);
  n.alb_map = L.linear("alb.map", 128, 256); n.alb_qkv = L.linear("alb.qkv", 256, 768); n.alb_o = L.linear("alb.o", 256, 256);
  n.alb_f1 = L.linear("alb.f1", 256, 768); n.alb_f2 = L.linear("alb.f2", 768, 256); n.benc = L.linear("benc", 256, 192);
  for (int i = 0; i < 4; i++) n.dur[i] = L.lstm("dur" + std::to_string(i), 192, V);
  for (int i = 0; i < 3; i++) n.dur_ln[i] = L.norm("dur" + std::to_string(i) + ".ln", 192, V);
  n.dur_proj = L.linear("dur.proj", 192, 50);
  for (int i = 0; i < 3; i++) { n.te_c[i] = L.linear("te.c" + std::to_string(i), 5 * 192, 192); n.te_ln[i] = L.norm("te.ln" + std::to_string(i), 192); }
  n.te_lstm = L.lstm("te.lstm", 192, V); n.asr0 = L.linear("asr0", 192, 512); n.asr2 = L.linear("asr2", 512, 512);
  n.pros = L.lstm("pros", 192, V);
  for (int k = 0; k < 2; k++) for (int i = 0; i < 3; i++) (k ? n.loud : n.pitch)[i] = L.res((k ? "N" : "F0") + std::to_string(i) + ".", i < 2 ? 192 : 96, i < 1 ? 192 : 96, V, i == 1);
  n.pitch_proj = L.f32("F0.proj", 97); n.loud_proj = L.f32("N.proj", 97); n.dec_f0 = L.f32("dec.F0", 4); n.dec_n = L.f32("dec.N", 4);
  n.dec_asr = L.linear("dec.asr", 512, 64); n.enc_n1 = L.norm("enc.n1", 514, V); n.enc_n2 = L.norm("enc.n2", 256, V);
  n.enc_c1 = L.linear("enc.c1", 512, 768); n.enc_c1f = L.f32("enc.c1f", 6 * 256); n.enc_c1b = L.f32("enc.c1b", 256);
  n.enc_c2 = L.linear("enc.c2", 768, 256); n.enc_sc = L.linear("enc.sc", 512, 256); n.enc_scf = L.f32("enc.scf", 2 * 256);
  for (int i = 0; i < 4; i++) n.dec[i] = L.res("dec" + std::to_string(i) + ".", 322, i < 3 ? 256 : 128, V, i == 3, 2);
  n.inp = L.linear("head.inp", 7 * 128, 160); n.out = L.linear("head.out", 160, 1282); n.outb = L.linear("head.outb", 160, 96);
  n.norm0 = L.norm("head.norm0", 160); n.norm1 = L.norm("head.norm1", 160);
  for (int i = 0; i < 4; i++) { const std::string k = "head" + std::to_string(i) + "."; n.next[i] = {L.f32(k + "dw.w", 7 * 160), L.f32(k + "dw.b", 160), L.norm(k + "n", 160), L.linear(k + "p1", 160, 480), L.linear(k + "p2", 480, 160)}; }
  return n;
}

// ---------------------------------------------------------------------------------------------------------------------
// Layers.
constexpr int kMaxTokens = 512, kMaxIn = 1024, kH = 96;                      // kH: LSTM state size

static void to_real(const float* x, int n, real* y) { int i = 0; for (; i + VR <= n; i += VR) store(y + i, narrow(load<vrf>(x + i))); for (; i < n; i++) y[i] = (real)x[i]; }

class Layers {
 protected:
  Arena mem;
  alignas(64) int8_t q_[32 * kMaxIn + 64], tmp_[32 * kMaxIn + 128];

  // Matrix times each of T rows; every row has its own input range, so the result does not depend on how rows are grouped.
  void linear(const Linear& l, const float* bias, const real* x, ptrdiff_t xs, int T, real* y, ptrdiff_t ys) { PROFILE("op.linear");
    if (!l.w) { for (int t = 0; t < T; t++) for (int o = 0; o < l.out; o++) { float a = bias[o]; const float* w = l.wf + size_t(o) * l.in; for (int i = 0; i < l.in; i++) a += w[i] * (float)x[t * xs + i]; y[t * ys + o] = (real)a; } return; }
    const int stride = round_up(l.in, 16); Range r[32];
    for (int t = 0; t < T; t += 32) {
      const int n = std::min(32, T - t);
      for (int i = 0; i < n; i++) { const real* p = x + (t + i) * xs; r[i] = range_of(p, l.in); quantize(p, l.in, r[i], q_ + i * stride); }
      qgemm(l, bias, q_, stride, r, false, n, y + t * ys, ys, tmp_);
    }
  }
  void linear(const Linear& l, const real* x, int T, real* y) { linear(l, l.b, x, l.in, T, y, l.out); }

  // Convolution over time with "same" padding. The whole input shares one range; rows() can then produce any part.
  struct ConvIn { const real* x; int8_t* q; Range r; int T, C, k; };
  ConvIn conv_in(const real* x, int T, int C, int k, bool quantised) { PROFILE("op.conv_in");
    ConvIn c{x, nullptr, {}, T, C, k}; const int pad = k / 2;
    if (quantised) {
      c.r = range_of(x, size_t(T) * C); c.q = mem.get<int8_t>(size_t(T + 2 * pad) * C + 16);
      memset(c.q, c.r.zero, size_t(pad) * C); quantize(x, size_t(T) * C, c.r, c.q + pad * C); memset(c.q + size_t(T + pad) * C, c.r.zero, size_t(pad) * C + 16);
    }
    return c;
  }
  void conv_rows(const Linear& l, const ConvIn& c, int t0, int t1, real* y) { PROFILE("op.conv_rows");
    if (l.w) return qgemm(l, l.b, c.q + size_t(t0) * c.C, c.C, &c.r, true, t1 - t0, y, l.out, tmp_);
    for (int t = t0; t < t1; t++, y += l.out) for (int o = 0; o < l.out; o++) {
      float a = l.b[o]; const float* w = l.wf + size_t(o) * l.in;
      for (int j = 0; j < c.k; j++) { const int u = t + j - c.k / 2; if (u >= 0 && u < c.T) for (int i = 0; i < c.C; i++) a += w[j * c.C + i] * (float)c.x[size_t(u) * c.C + i]; }
      y[o] = (real)a;
    }
  }
  void conv(const Linear& l, const real* x, int T, int C, real* y) { Scope s(mem); const ConvIn c = conv_in(x, T, C, l.in / C, l.w); conv_rows(l, c, 0, T, y); }

  static void layer_norm(real* x, int T, const Norm& n, float eps) { PROFILE("op.layer_norm");
    const int C = n.n; real a[768], c[768]; to_real(n.a, C, a); to_real(n.c, C, c);
    for (int t = 0; t < T; t++, x += C) {
      vrf s = vrf(0.0f), v = vrf(0.0f);                                      // sums of up to kBlock vectors in `real`, then widened: conversions are slow
      for (int i = 0; i < C;) { vr z = vr((real)0); for (const int e = std::min(C, i + kBlock * VR); i < e; i += VR) z += loadr(x + i); s += widen(z); }
      const float mean = hsum(s) / C; const vr m = vr((real)mean);
      for (int i = 0; i < C;) { vr z = vr((real)0); for (const int e = std::min(C, i + kBlock * VR); i < e; i += VR) { const vr d = loadr(x + i) - m; z = fma(z, d, d); } v += widen(z); }
      const vr k = vr((real)(1.0f / std::sqrt(hsum(v) / C + eps)));
      for (int i = 0; i < C; i += VR) store(x + i, fma(loadr(c + i), (loadr(x + i) - m) * k, loadr(a + i)));
    }
  }
  static constexpr int kBlock = 8;

  // Instance normalisation over time, then a * x + c, then leaky ReLU (slope 0.2). weight: how often each row counts.
  void adain_relu(const real* x, int T, int C, const Norm& n, int voice, real* y, const int32_t* weight = nullptr, int total = 0) { PROFILE("op.adain");
    Scope sc(mem); const int P = round_up(C, VR); float *s = mem.get<float>(P), *v = mem.get<float>(P); real *k = mem.get<real>(P), *m = mem.get<real>(P), *b = mem.get<real>(P);
    moments(x, T, C, s, v, weight, total); const float *na = n.a + size_t(voice) * n.n, *nc = n.c + size_t(voice) * n.n;
    for (int i = 0; i < C; i++) { m[i] = (real)s[i]; k[i] = (real)(na[i] / std::sqrt(v[i] + 1e-5f)); b[i] = (real)nc[i]; }
    for (int t = 0; t < T; t++, x += C, y += C) {
      int i = 0;
      for (; i + VR <= C; i += VR) { const vr z = fma(loadr(b + i), loadr(x + i) - loadr(m + i), loadr(k + i)); store(y + i, vmax(z, z * (real)0.2)); }
      for (; i < C; i++) { const float z = (float)b[i] + ((float)x[i] - (float)m[i]) * (float)k[i]; y[i] = (real)std::max(z, 0.2f * z); }
    }
  }
  // The pitch channel reaches hundreds of Hz, whose squares overflow half precision. It is always among the last C % VR channels,
  // which are summed as floats.
  static void moments(const real* x, int T, int C, float* mean, float* var, const int32_t* weight, int total) {
    memset(mean, 0, C * sizeof(float)); memset(var, 0, C * sizeof(float)); const float inv = 1.0f / (weight ? total : T); const int V = C / VR * VR; real m[1024];
    for (int pass = 0; pass < 2; pass++) {
      for (int t0 = 0; t0 < T; t0 += kBlock) {                               // blocks of a few rows in `real`, as in layer_norm
        const int n = std::min(kBlock, T - t0); const real* p = x + size_t(t0) * C; vr w[kBlock]; for (int t = 0; t < n; t++) w[t] = vr((real)(weight ? weight[t0 + t] : 1));
        for (int i = 0; i < V; i += VR) {
          vr z = vr((real)0); float* o = (pass ? var : mean) + i;
          if (!pass) for (int t = 0; t < n; t++) z = fma(z, loadr(p + t * C + i), w[t]);
          else for (int t = 0; t < n; t++) { const vr d = loadr(p + t * C + i) - loadr(m + i); z = fma(z, d * w[t], d); }
          store(o, load<vrf>(o) + widen(z));
        }
        for (int i = V; i < C; i++) for (int t = 0; t < n; t++) { const float v = (float)p[t * C + i], q = (float)w[t][0]; if (!pass) mean[i] += q * v; else { const float d = v - (float)m[i]; var[i] += q * d * d; } }
      }
      for (int i = 0; i < C; i++) { float& o = (pass ? var : mean)[i]; o *= inv; if (!pass) m[i] = (real)o; }
    }
  }

  // Bidirectional LSTM. Output row f reads input row map[f] (or f): repeated input rows are multiplied only once.
  void lstm(const Lstm& l, int voice, const real* x, int T, const int32_t* map, int F, real* y) { PROFILE("op.lstm");
    Scope sc(mem); real* g = mem.get<real>(size_t(T) * 8 * kH); linear(l.x, l.bias + size_t(voice) * 8 * kH, x, l.x.in, T, g, 8 * kH);
    for (int d = 0; d < 2; d++) {
      alignas(64) real h[kH] = {}, c[kH] = {}, z[4 * kH];
      for (int k = 0; k < F; k++) {
        const int f = d ? F - 1 - k : k; const real* in = g + size_t(map ? map[f] : f) * 8 * kH + d * 4 * kH;
        if (l.r[d].w) qgemv(l.r[d].w, l.r[d].s, 4 * kH, kH, h, in, z); else fgemv(l.r[d].f, 4 * kH, kH, h, in, z);
        for (int i = 0; i < kH; i += VR) {
          const vr cn = fma(vsigmoid(loadr(z + 2 * kH + i)) * loadr(c + i), vsigmoid(loadr(z + i)), vtanh(loadr(z + 3 * kH + i)));
          store(c + i, cn); store(h + i, vsigmoid(loadr(z + kH + i)) * vtanh(cn));
        }
        memcpy(y + size_t(f) * 2 * kH + d * kH, h, sizeof h);
      }
    }
  }

  // Kokoro's AdaIN residual block. [T][cin] -> [T or 2T][cout]
  void res_block(const ResBlock& b, int voice, const real* x, int T, real* y) {
    Scope sc(mem); const int U = b.pool.w ? 2 * T : T; real* a = mem.get<real>(size_t(T) * b.cin); adain_relu(x, T, b.cin, b.n1, voice, a);
    if (b.pool.w) { real* u = mem.get<real>(size_t(U) * b.cin); upsample(b.pool, a, T, b.cin, u); a = u; }
    real *h = mem.get<real>(size_t(U) * b.cout), *r = h; conv(b.c1, a, U, b.cin, h); adain_relu(h, U, b.cout, b.n2, voice, h); conv(b.c2, h, U, b.cout, y);
    if (b.sc.in) { linear(b.sc, b.sc.b, x, b.cin, T, r, b.cout); if (b.scf) { alignas(64) real w[2 * 256]; to_real(b.scf, 2 * b.cout, w); for (int t = 0; t < T; t++) add_raw(w, b.cout, x + size_t(t) * b.cin + b.sc.in, b.cin - b.sc.in, r + size_t(t) * b.cout); } }
    const real* s = b.sc.in ? r : x;
    for (int u = 0; u < U; u++) half_sum(y + size_t(u) * b.cout, s + size_t(b.pool.w ? u / 2 : u) * b.cout, b.cout);
  }
  static void half_sum(real* y, const real* s, int C) { for (int i = 0; i < C; i += VR) store(y + i, (loadr(y + i) + loadr(s + i)) * (real)0.70710678); }
  // y += v[0] * w[0][:] + v[1] * w[1][:] ...   for the few channels that stay in float
  static void add_raw(const real* w, int C, const real* v, int n, real* y) {
    for (int i = 0; i < C; i += VR) { vr a = loadr(y + i); for (int j = 0; j < n; j++) a = fma(a, loadr(w + j * C + i), vr(v[j])); store(y + i, a); }
  }
  static void upsample(const Pool& p, const real* x, int T, int C, real* y) {
    alignas(64) real w[4][512]; for (int k = 0; k < 3; k++) to_real(p.w + k * C, C, w[k]); to_real(p.b, C, w[3]); const int V = C / VR * VR;
    for (int t = 0; t < T; t++, x += C, y += 2 * C) {
      const bool more = t + 1 < T;                                           // y[2t] = x[t] w1 + b,  y[2t+1] = x[t] w2 + x[t+1] w0 + b
      for (int i = 0; i < V; i += VR) { const vr v = loadr(x + i), u = more ? loadr(x + C + i) : vr((real)0), b = loadr(w[3] + i); store(y + i, fma(b, v, loadr(w[1] + i))); store(y + C + i, fma(fma(b, v, loadr(w[2] + i)), u, loadr(w[0] + i))); }
      for (int i = V; i < C; i++) { const float v = (float)x[i], u = more ? (float)x[C + i] : 0.0f, b = (float)w[3][i]; y[i] = (real)(b + v * (float)w[1][i]); y[C + i] = (real)(b + v * (float)w[2][i] + u * (float)w[0][i]); }
    }
  }

  // Products of two activation matrices, for attention: y[rows][16 * panels] = a[rows][depth] * b, b packed as [panel][depth][16].
  static void pack_transposed(const real* x, ptrdiff_t stride, int depth, int cols, real* out) {       // column c of b is row c of x
    for (int p = 0; p < cols; p += 16, out += 16 * depth) for (int h = 0; h < 16; h += VR) {
      const real* r[VR]; for (int l = 0; l < VR; l++) r[l] = x + std::min(p + h + l, cols - 1) * stride;     // past the end: repeats, never used
      for (int d = 0; d < depth; d += VR) { vr o[VR]; transpose(r, o); for (int i = 0; i < VR; i++) store(out + (d + i) * 16 + h, o[i]); for (int l = 0; l < VR; l++) r[l] += VR; }
    }
  }
  static void pack(const real* x, ptrdiff_t stride, int depth, int cols, real* out) {                  // b is x; cols is a multiple of 16
    for (int p = 0; p < cols; p += 16) for (int d = 0; d < depth; d++, out += 16) memcpy(out, x + d * stride + p, 16 * sizeof(real));
  }
  template <int R> static PRD_INLINE void tile16(const real* a, ptrdiff_t as, const real* b, int depth, real* y, ptrdiff_t ys) {
    constexpr int N = 16 / VR; vr s[R][N];
#pragma clang loop unroll(full)
    for (int r = 0; r < R; r++) for (int j = 0; j < N; j++) s[r][j] = vr((real)0);
    for (int d = 0; d < depth; d++, b += 16)
#pragma clang loop unroll(full)
      for (int r = 0; r < R; r++) { const vr v = vr(a[r * as + d]);
#pragma clang loop unroll(full)
        for (int j = 0; j < N; j++) s[r][j] = fma(s[r][j], loadr(b + j * VR), v); }
#pragma clang loop unroll(full)
    for (int r = 0; r < R; r++) for (int j = 0; j < N; j++) store(y + r * ys + j * VR, s[r][j]);
  }
  static void gemm16(const real* a, ptrdiff_t as, int rows, const real* b, int depth, int panels, real* y, ptrdiff_t ys) {
    for (int p = 0; p < panels; p++, b += size_t(depth) * 16, y += 16) {
      int r = 0; auto tile = [&]<int R>() { for (; r + R <= rows; r += R) tile16<R>(a + r * as, as, b, depth, y + r * ys, ys); };
      if (VR == 8) tile.template operator()<8>();
      tile.template operator()<4>(); tile.template operator()<2>(); tile.template operator()<1>();
    }
  }
};

// ---------------------------------------------------------------------------------------------------------------------
class EngineImpl final : public prd::Engine, private Layers {
 public:
  EngineImpl(const Weights& w, const char* name) : net_(load_net(w)), name_(name) {}
  size_t scratch_bytes() const override { return mem.capacity() + keep_.capacity() + sizeof(*this); }
  void trim() override { mem.trim(); keep_.trim(); }
  const char* variant() const override { return name_; }

  Result run(const Job& job) override {
    job_ = &job; const int T = job.n;
    keep_.reserve(size_t(T) * (192 + 512) * sizeof(real) + 1024); mem.reserve(size_t(T) * (T + 2400) * sizeof(real) + 16384);
    real *d = keep_.get<real>(size_t(T) * 192), *asr = keep_.get<real>(size_t(T) * 512); int32_t dur[kMaxTokens];
    durations(d, dur); int F = 0; for (int t = 0; t < T; t++) F += dur[t];
    if (job.durations && !job.durations(dur, T, F)) return prd::kStopped;
    phonemes(asr);
    mem.reserve(size_t(F) * (2600 * sizeof(real) + 1024) + size_t(T) * 1600 * sizeof(real) + 16384);
    float* f0 = mem.get<float>(2 * F + 8); const int n = 2 * F; real* x = mem.get<real>(size_t(n) * 128);
    trunk(d, asr, dur, T, F, f0, x);
    return speak(x, f0, n);
  }

 private:
  void tap(const char* name, const real* x, size_t n) { if (job_->tap) { std::vector<float> v(n); for (size_t i = 0; i < n; i++) v[i] = (float)x[i]; job_->tap(name, v.data(), n); } }

  // --- text side -------------------------------------------------------------------------------------------------------
  static void add_norm(real* x, const real* y, int T, const Norm& n, float eps) { for (size_t i = 0; i < size_t(T) * n.n; i += VR) store(x + i, loadr(x + i) + loadr(y + i)); layer_norm(x, T, n, eps); }

  void durations(real* d, int32_t* dur) { PROFILE("1 albert+durations");                                    // ALBERT, then the duration encoder and predictor
    Scope sc(mem); const Net& N = net_; const int T = job_->n, voice = job_->voice; const int32_t* ids = job_->ids;
    real *h = mem.get<real>(size_t(T) * 256), *a = mem.get<real>(size_t(T) * 256), *w = mem.get<real>(size_t(T) * 768);
    for (int t = 0; t < T; t++) for (int i = 0; i < 128; i++) a[t * 128 + i] = (real)N.alb_tok[ids[t] * 128 + i] + (real)N.alb_pos[t * 128 + i];
    layer_norm(a, T, N.alb_lne, 1e-12f); linear(N.alb_map, a, T, h);
    for (int layer = 0; layer < 6; layer++) {
      linear(N.alb_qkv, h, T, w); attention(w, T, a); linear(N.alb_o, a, T, w); add_norm(h, w, T, N.alb_ln1, 1e-12f);
      linear(N.alb_f1, h, T, w); for (size_t i = 0; i < size_t(T) * 768; i += VR) store(w + i, vgelu_tanh(loadr(w + i)));
      linear(N.alb_f2, w, T, a); add_norm(h, a, T, N.alb_ln2, 1e-12f);
    }
    tap("albert", h, size_t(T) * 256);
    linear(N.benc, h, T, d);
    for (int i = 0; i < 3; i++) {
      lstm(N.dur[i], voice, d, T, nullptr, T, a);
      const Norm& n = N.dur_ln[i]; memcpy(d, a, size_t(T) * 192 * sizeof(real)); layer_norm(d, T, {n.a + voice * 192, n.c + voice * 192, 192}, 1e-5f);
    }
    lstm(N.dur[3], voice, d, T, nullptr, T, a); linear(N.dur_proj, N.dur_proj.b, a, 192, T, w, 56);
    for (int t = 0; t < T; t++) {
      float s = 0; for (int i = 0; i < 50; i++) s += 1.0f / (1.0f + std::exp(-(float)w[t * 56 + i]));
      dur[t] = std::max(1, (int)std::nearbyint(s / job_->speed));
    }
    tap("d", d, size_t(T) * 192);
  }

  void attention(const real* qkv, int T, real* out) { PROFILE("op.attention");                        // 4 heads of 64
    Scope sc(mem); const int P = round_up(T, 16); real *k = mem.get<real>(size_t(P) * 64), *v = mem.get<real>(size_t(T) * 64), *s = mem.get<real>(size_t(T) * P);
    for (int h = 0; h < 4; h++) {
      pack_transposed(qkv + 256 + 64 * h, 768, 64, T, k); pack(qkv + 512 + 64 * h, 768, T, 64, v);
      gemm16(qkv + 64 * h, 768, T, k, 64, P / 16, s, P);
      for (int t = 0; t < T; t++) softmax(s + size_t(t) * P, T, (real)0.125);
      gemm16(s, P, T, v, T, 4, out + 64 * h, 256);
    }
  }
  static void softmax(real* x, int n, real scale) {
    for (int i = n; i < round_up(n, VR); i++) x[i] = x[0];                    // padding must not win the maximum
    vr m = loadr(x); for (int i = VR; i < n; i += VR) m = vmax(m, loadr(x + i));
    real top = m[0]; for (int i = 1; i < VR; i++) top = std::max(top, (real)m[i]);
    float sum = 0; for (int i = 0; i < n; i += VR) { const vr e = vexp((loadr(x + i) - top) * scale); store(x + i, e); if (i + VR <= n) sum += hsum(widen(e)); else for (int j = i; j < n; j++) sum += (float)x[j]; }
    const real k = (real)(1.0f / sum); for (int i = 0; i < n; i += VR) store(x + i, loadr(x + i) * k);
  }

  void phonemes(real* asr) { PROFILE("2 phonemes");                                                  // what each phoneme sounds like, 512 numbers per token
    Scope sc(mem); const Net& N = net_; const int T = job_->n; real *e = mem.get<real>(size_t(T) * 192), *f = mem.get<real>(size_t(T) * 192), *w = mem.get<real>(size_t(T) * 512);
    for (int t = 0; t < T; t++) for (int i = 0; i < 192; i++) e[t * 192 + i] = (real)N.te_tok[job_->ids[t] * 192 + i];
    for (int i = 0; i < 3; i++) { conv(N.te_c[i], e, T, 192, f); layer_norm(f, T, N.te_ln[i], 1e-5f); for (int j = 0; j < T * 192; j += VR) { const vr v = loadr(f + j); store(f + j, vmax(v, v * (real)0.2)); } std::swap(e, f); }
    lstm(N.te_lstm, 0, e, T, nullptr, T, f); linear(N.asr0, f, T, w); for (int i = 0; i < T * 512; i += VR) store(w + i, vgelu_erf(loadr(w + i)));
    linear(N.asr2, w, T, asr); tap("asr", asr, size_t(T) * 512);
  }

  // --- pitch, loudness, decoder trunk -----------------------------------------------------------------------------------
  void curve(const ResBlock* b, const float* proj, const real* x, int F, float* out) { PROFILE("op.curve");   // [F][192] -> [2F]
    Scope sc(mem); const int v = job_->voice; real *p = mem.get<real>(size_t(F) * 192), *q = mem.get<real>(size_t(F) * 192);
    res_block(b[0], v, x, F, p); res_block(b[1], v, p, F, q); res_block(b[2], v, q, 2 * F, p);
    for (int t = 0; t < 2 * F; t++) { vrf a = vrf(0.0f); for (int i = 0; i < 96; i += VR) a = fma(a, widen(loadr(p + t * 96 + i)), load<vrf>(proj + i)); out[t] = hsum(a) + proj[96]; }
  }
  static void halve(const float* w, const float* x, int F, real* y) {         // 3-tap convolution, stride 2
    for (int f = 0; f < F; f++) y[f] = (real)((f ? x[2 * f - 1] * w[0] : 0.0f) + x[2 * f] * w[1] + x[2 * f + 1] * w[2] + w[3]);
  }

  void trunk(const real* d, const real* asr, const int32_t* dur, int T, int F, float* f0, real* out) { PROFILE("4 trunk (with 3)");
    Scope sc(mem); const Net& N = net_; const int voice = job_->voice;
    int32_t* tok = mem.get<int32_t>(F); for (int t = 0, f = 0; t < T; t++) for (int i = 0; i < dur[t]; i++) tok[f++] = t;
    real *curves = mem.get<real>(size_t(F) * 2), *x = mem.get<real>(size_t(F) * 256);
    {
      Scope s2(mem); float* loud = mem.get<float>(2 * F + 8); real* en = mem.get<real>(size_t(F) * 192);
      lstm(N.pros, voice, d, T, tok, F, en); curve(N.pitch, N.pitch_proj, en, F, f0); curve(N.loud, N.loud_proj, en, F, loud);
      if (job_->tap) { job_->tap("f0", f0, 2 * F); job_->tap("loud", loud, 2 * F); }
      real* t = mem.get<real>(F); halve(N.dec_f0, f0, F, t); for (int f = 0; f < F; f++) curves[2 * f] = t[f]; halve(N.dec_n, loud, F, t); for (int f = 0; f < F; f++) curves[2 * f + 1] = t[f];
    }
    encode(asr, curves, tok, dur, T, F, x); tap("encode", x, size_t(F) * 256);
    real* res = mem.get<real>(size_t(T) * 64); linear(N.dec_asr, asr, T, res); real* cat = mem.get<real>(size_t(F) * 322);
    for (int i = 0; i < 4; i++) {
      for (int f = 0; f < F; f++) { real* c = cat + size_t(f) * 322; memcpy(c, x + size_t(f) * 256, 256 * sizeof(real)); memcpy(c + 256, res + size_t(tok[f]) * 64, 64 * sizeof(real)); c[320] = curves[2 * f]; c[321] = curves[2 * f + 1]; }
      res_block(N.dec[i], voice, cat, F, i < 3 ? x : out); if (i < 3) tap("decode", x, size_t(F) * 256);
    }
    tap("trunk", out, size_t(F) * 2 * 128);
  }

  // The first decoder block. Its 512 phoneme channels are constant within a token, so all of their products are computed
  // per token (once for each of the three taps) and only added up per frame.
  void encode(const real* asr, const real* curves, const int32_t* tok, const int32_t* dur, int T, int F, real* y) { PROFILE("op.encode");
    Scope sc(mem); const Net& N = net_; const int voice = job_->voice; const Norm n1 = {N.enc_n1.a + voice * 514, N.enc_n1.c + voice * 514, 512}, nc = {n1.a + 512, n1.c + 512, 2};
    real *a = mem.get<real>(size_t(T) * 512), *taps = mem.get<real>(size_t(T) * 768), *c = mem.get<real>(size_t(F) * 2), *h = mem.get<real>(size_t(F) * 256), *s = mem.get<real>(size_t(T) * 256);
    adain_relu(asr, T, 512, n1, 0, a, dur, F); linear(N.enc_c1, a, T, taps); adain_relu(curves, F, 2, nc, 0, c);
    alignas(64) real w[7][256]; to_real(N.enc_c1f, 6 * 256, w[0]); to_real(N.enc_c1b, 256, w[6]);
    for (int f = 0; f < F; f++) {
      const real *p0 = f ? taps + size_t(tok[f - 1]) * 768 : nullptr, *p1 = taps + size_t(tok[f]) * 768 + 256, *p2 = f + 1 < F ? taps + size_t(tok[f + 1]) * 768 + 512 : nullptr;
      for (int i = 0; i < 256; i += VR) {
        vr v = loadr(w[6] + i) + loadr(p1 + i); if (p0) v += loadr(p0 + i); if (p2) v += loadr(p2 + i);
        for (int k = 0; k < 3; k++) { const int u = f - 1 + k; if (u >= 0 && u < F) for (int j = 0; j < 2; j++) v = fma(v, loadr(w[2 * k + j] + i), vr(c[2 * u + j])); }
        store(h + size_t(f) * 256 + i, v);
      }
    }
    adain_relu(h, F, 256, N.enc_n2, voice, h); conv(N.enc_c2, h, F, 256, y); linear(N.enc_sc, asr, T, s);
    to_real(N.enc_scf, 2 * 256, w[0]);
    for (int f = 0; f < F; f++) { memcpy(h, s + size_t(tok[f]) * 256, 256 * sizeof(real)); add_raw(w[0], 256, curves + 2 * f, 2, h); half_sum(y + size_t(f) * 256, h, 256); }
  }

  // --- head, streaming ---------------------------------------------------------------------------------------------------
#ifndef PRD_FEED
#define PRD_FEED 16                                                          // tests build other values: the audio must not change by a bit
#endif
  static constexpr int kD = 160, kFeed = PRD_FEED, kFlush = 12, kRows = kFeed + 16;        // width, half frames per step, extra rows in the last step, output rows kept
  // One ConvNeXt block with the last frames of its input, so that it can be fed in pieces. Output lags the input by 3 frames.
  struct Stage { real x[(6 + kFeed + kFlush) * kD]; int have; };

  int next_block(const NextBlock& b, Stage& s, const real* in, int m, bool end, real* out) { PROFILE("5 next_block");
    memcpy(s.x + size_t(s.have) * kD, in, size_t(m) * kD * sizeof(real)); s.have += m;
    if (end) { memset(s.x + size_t(s.have) * kD, 0, 3 * kD * sizeof(real)); s.have += 3; }
    const int k = std::max(0, s.have - 6); alignas(64) real h[(kFeed + kFlush) * kD], w[(kFeed + kFlush) * 480];
    alignas(64) real dw[8][kD]; to_real(b.w, 7 * kD, dw[0]); to_real(b.b, kD, dw[7]);
    for (int t = 0; t < k; t++) for (int i = 0; i < kD; i += VR) {
      vr a = loadr(dw[7] + i);
      for (int j = 0; j < 7; j++) a = fma(a, loadr(s.x + (t + j) * kD + i), loadr(dw[j] + i));
      store(h + t * kD + i, a);
    }
    layer_norm(h, k, b.n, 1e-5f); linear(b.p1, h, k, w); for (int i = 0; i < k * 480; i += VR) store(w + i, vgelu_erf(loadr(w + i)));
    linear(b.p2, w, k, h); for (int i = 0; i < k * kD; i += VR) store(out + i, loadr(s.x + 3 * kD + i) + loadr(h + i));
    memmove(s.x, s.x + size_t(k) * kD, size_t(s.have - k) * kD * sizeof(real)); s.have -= k; return k;
  }

  Result speak(const real* x, const float* f0, int n) {
    const Net& N = net_; const ConvIn in = conv_in(x, n, 128, 7, N.inp.w); alignas(64) real a[(kFeed + kFlush) * kD], b[(kFeed + kFlush) * kD]; float pcm[Signal::kStep];
    signal_.start(f0, n, job_->seed, job_->noise); for (Stage& s : stage_) { memset(s.x, 0, 3 * kD * sizeof(real)); s.have = 3; }
    int fed = 0, made = 0;                                                    // half frames that entered the head, rows of output so far
    while (signal_.next_batch() < signal_.batches()) {
      while (made < Signal::rows_needed(signal_.next_batch(), n)) {
        int m = std::min(kFeed, n - fed); const bool end = fed + m == n;
        conv_rows(N.inp, in, fed, fed + m, a); layer_norm(a, m, N.norm0, 1e-5f); fed += m;
        real *p = a, *q = b; for (int i = 0; i < 4; i++) { m = next_block(N.next[i], stage_[i], p, m, end, q); std::swap(p, q); }
        PROFILE("6 head out"); layer_norm(p, m, N.norm1, 1e-5f);
        for (int i = 0, c; i < m; i += c) {                                   // into the ring, in at most two pieces
          const int r = (made + i) % kRows; c = std::min(m - i, kRows - r);
          linear(N.out, N.out.b, p + i * kD, kD, c, out_[r], 1288); linear(N.outb, N.outb.b, p + i * kD, kD, c, outb_[r], 96);
        }
        if (job_->tap) for (int i = 0; i < m; i++) { tap("out", out_[(made + i) % kRows], 1282); tap("outb", outb_[(made + i) % kRows], 96); }
        made += m;
      }
      const int c = signal_.run([&](int i) { return out_[i % kRows]; }, [&](int i) { return outb_[i % kRows]; }, pcm);
      if (c && !job_->sink(pcm, c)) return prd::kStopped;
    }
    return prd::kDone;
  }

  Net net_; const char* name_; const Job* job_ = nullptr; Arena keep_; Signal signal_; Stage stage_[4]; real out_[kRows][1288], outb_[kRows][96];
};

prd::Engine* make(const Weights& w, int isa, const char* name, std::string& error) {   // the variant's entry point, see api.cpp
  g_isa = (Isa)isa;
  try { return new EngineImpl(w, name); } catch (const std::exception& e) { error = e.what(); return nullptr; }
}

}  // namespace PRD_NS
