// SPDX-License-Identifier: AGPL-3.0-or-later
// Signal part of the head (vhead.py, SourceFilterHead2): a bank of harmonics and white noise, filtered in the short-time
// Fourier domain by the gains the network predicts, then overlap-added. Works in batches of eight frames, so memory is
// constant and audio comes out as soon as the network's rows for a batch exist.
//
// Forward transforms run in `real`: on ARM that is half precision, eight signals at once. Their rounding noise is 55 to
// 60 dB below the flat spectra they produce. The final inverse transform mixes loud and quiet frequencies and stays in float.
#pragma once
#include "fft.h"
#include "profile.h"
#include "vmath.h"

namespace PRD_NS {

class Signal {
 public:
  static constexpr int kFrame = 300, kHop = 150, kN = 600, kBins = kN / 2 + 1, kG = 80, kC = 8, kRow = kC * kG + 1;   // main transform
  static constexpr int kHopB = 75, kNB = 150, kBinsB = kNB / 2 + 1, kGB = 24;                                         // burst transform
  static constexpr int kBatch = 8, kStep = kBatch * kHop;                                                             // frames and samples per batch

  Signal() {
    auto warp = [](int bins, int G, int16_t* idx, auto* w) {                 // position of every bin between G points on a mel-like axis
      for (int b = 0; b < bins; b++) { const double f = 12000.0 * b / (bins - 1), p = std::log1p(f / 700) / std::log1p(12000.0 / 700) * (G - 1); const int i = std::min(std::max((int)std::floor(p), 0), G - 2); idx[b] = (int16_t)i; w[b] = (real)(p - i); }
    };
    warp(kBins, kG, idx_, frac_); warp(kBinsB, kGB, idxb_, fracb_);
    auto hann = [](int i, int n) { return 0.5 - 0.5 * std::cos(2 * M_PI * i / n); };
    for (int i = 0; i < kN; i++) { win_[i] = (real)(0.5 * hann(i, kN)); winout_[i] = (float)(hann(i, kN) / kN / 1.5); }
    for (int i = 0; i < kNB; i++) { const double a = hann(i, kNB), b = hann((i + kNB / 2) % kNB, kNB); winb_[i] = (real)(0.5 * a); winoutb_[i] = (float)(a / kNB / (a * a + b * b) / kBurstScale); }
    for (int i = 0; i < kHop; i++) { const double a = hann(kN - kHop + i, kN); edge_[i] = (float)(1.5 / (1.5 - a * a)); }     // the first samples lack the frame before the start
  }

  // f0: pitch in Hz per half frame (n of them, even). noise: null, or n * 300 samples to use instead of the generator.
  void start(const float* f0, int n, uint64_t seed, const float* noise) {
    f0_ = f0; n_ = n; S_ = n * kFrame; seed_ = seed; noise_ = noise; made_ = madeb_ = batch_ = 0; phase_ = 0; memset(ola_, 0, sizeof ola_);
  }
  int batches() const { return 2 * n_ / kBatch + 1; }
  int next_batch() const { return batch_; }
  static int rows_needed(int batch, int n) { return std::min(n, (batch + 1) * kBatch / 2); }   // network rows that must exist before the batch can run

  // Runs the next batch. row(i), rowb(i): the network's outputs for half frame i. Returns how many samples became final.
  template <class R, class B> int run(const R& row, const B& rowb, float* pcm) {
    const int b = batch_++, base = b * kStep;                                 // sample at the centre of the batch's first frame
    fill(base); if (voiced(b)) voiced_batch(b, row); else noise_batch(b, row);
    burst(b, rowb);
    const int start = base - kN / 2, from = std::max(0, start), to = std::min(S_, start + kStep), count = std::max(0, to - from);
    memcpy(pcm, ola_ + (from - start), count * sizeof(float));
    for (int i = from; i < std::min(to, kHop); i++) pcm[i - from] *= edge_[i];
    for (int i = std::max(from, S_ - kHop + 1); i < to; i++) pcm[i - from] *= edge_[S_ - i];     // and the last ones the frame after the end
    memmove(ola_, ola_ + kStep, kTail * sizeof(float)); memset(ola_ + kTail, 0, kStep * sizeof(float));
    return count;
  }

  // 300 values with mean 0 and variance 1 that depend only on (seed, block), so chunks can be made in any order. Each is a
  // sum of four uniform bytes: close to normal already, and exactly so for the ear after the transform has mixed hundreds of them.
  static void white(uint64_t seed, int block, real* out) {
    typedef uint32_t vu __attribute__((ext_vector_type(4))); typedef int16_t vs __attribute__((ext_vector_type(8)));
    auto mix = [](uint64_t z) { z += 0x9e3779b97f4a7c15ull; z = (z ^ (z >> 30)) * 0xbf58476d1ce4e5b9ull; z = (z ^ (z >> 27)) * 0x94d049bb133111ebull; return z ^ (z >> 31); };
    vu s[2]; for (int k = 0; k < 4; k++) { const uint64_t z = mix(seed + mix(uint64_t(block) * 4 + k)); s[0][k] = (uint32_t)z | 1; s[1][k] = (uint32_t)(z >> 32) | 1; }
    for (int i = 0; i < kFrame; i += 8) {
      vs sum = 0;
      for (int k = 0; k < 2; k++) {
        vu x = s[k]; x ^= x << 13; x ^= x >> 17; x ^= x << 5; s[k] = x; const vs w = (vs)x;
        sum += (w >> 8) + ((w << 8) >> 8);                                    // two signed bytes per lane
      }
      alignas(16) real t[8];                                                 // a byte's mean is -1/2 and its variance (65536 - 1) / 12
#if PRD_FP16
      store(t, ((vr)(sum + (vs)vr(1536)) - (real)1534) * (real)0.0067658);    // integer to half precision without a conversion, see vmath.h
#else
      const auto f = (__builtin_convertvector(sum, vf8) + 2.0f) * 0.0067658f; store(t, f);
#endif
      memcpy(out + i, t, std::min(8, kFrame - i) * sizeof(real));
    }
  }

 private:
  typedef float vf8 __attribute__((ext_vector_type(8)));
  static constexpr int kPre = 304, kBuf = kPre + kStep + 2 * kFrame, kTail = kN + kHop;       // samples kept before a batch; size of a source buffer; size of the overlap
  static constexpr float kBurstScale = 32;                                   // burst gains are kept 32 times too large, which half precision needs for very quiet ones

  // --- sources: sig_[0] harmonics, [1] noise, [2..5] noise * {cos, sin}(m * phase) for m = 1, 2. sig_[k][kPre + i] is sample base + i ---
  void fill(int base) {
    PROFILE("6 fill");
    if (base) for (auto& s : sig_) memmove(s, s + kStep, (kPre + kFrame) * sizeof(real));
    for (const int want = std::min(n_, base / kFrame + 5); made_ < want; made_++) { const int at = kPre + made_ * kFrame - base; noise(made_, sig_[1] + at); tone(made_, at); }
    if (!base) for (auto& s : sig_) for (int i = 1; i <= 300; i++) s[kPre - i] = s[kPre + i];                                       // reflected at both ends
    if (made_ == n_) for (auto& s : sig_) for (int t = S_; t < S_ + 300 && kPre + t - base < kBuf; t++) s[kPre + t - base] = s[kPre + 2 * (S_ - 1) - t - base];
  }
  void noise(int i, real* out) const { if (noise_) for (int t = 0; t < kFrame; t++) out[t] = (real)noise_[size_t(i) * kFrame + t]; else white(seed_, i, out); }

  // The harmonic source is 0.1 * the sum of sin(2 pi k c), k = 1..K, with c the running phase in cycles and K the number of
  // harmonics below 11 kHz (at most 64). That sum has a closed form: sin(pi K c) sin(pi (K + 1) c) / sin(pi c).
  // The phase moves at a constant rate from the centre of one half frame to the centre of the next.
  void tone(int i, int at) {
    const float f = f0_[i]; const double step = (double)f * kFrame / 24000.0, prev = phase_, next = i + 1 < n_ ? (double)f0_[i + 1] * kFrame / 24000.0 : 0.0; phase_ = prev + step; phase_ -= std::floor(phase_);
    if (!is_voiced(f)) { for (int k = 0; k < 6; k++) if (k != 1) memset(sig_[k] + at, 0, kFrame * sizeof(real)); return; }
    int K = 0; while (K < 64 && f * (K + 1) < 11000) K++;
    if (i) glide(prev, step, 0.5, K, at); else glide(phase_, 0, 0, K, at);
    glide(phase_, next, 0, K, at + kHop);
  }
  void glide(double c0, double rate, double from, int K, int at) {           // 150 samples: phase c0 + rate * (from + (t + 1/2) / 300)
    const double inc = rate / kFrame, c1 = c0 + rate * (from + 0.5 / kFrame); auto turns = [&](double x) { return (float)(x - 2 * std::nearbyint(x / 2)); };
    vf kr, ki, dr, di;                                                       // e^(i pi K c) for four samples, and its step to the next four
    vsincospi(vf{turns(K * c1), turns(K * (c1 + inc)), turns(K * (c1 + 2 * inc)), turns(K * (c1 + 3 * inc))}, ki, kr); vsincospi(vf(turns(4 * K * inc)), di, dr);
    alignas(16) real o[6][kHop + 2 + 8]; const real* nz = sig_[1] + at;
    for (int t = 0; t < kHop; t += VR) {
      vrf e, wc, ws;
      for (int h = 0; h < VR; h += 4) {
        vf c = (float)(c1 - std::nearbyint(c1)) + (float)inc * (vf{0, 1, 2, 3} + (float)(t + h)); c = c - vround(c);        // [-1/2, 1/2]
        const vf z = c * c; vf s1 = fma(vf(8.2145887e-2f), z, vf(-7.3704309e-3f)); s1 = fma(vf(-5.9926453e-1f), z, s1); s1 = fma(vf(2.5501640f), z, s1); s1 = fma(vf(-5.1677128f), z, s1); s1 = c * fma(vf(3.14159265f), z, s1);
        vf c_ = fma(vf(-2.5806891e-2f), z, vf(1.9295743e-3f)); c_ = fma(vf(2.3533063e-1f), z, c_); c_ = fma(vf(-1.3352628f), z, c_); c_ = fma(vf(4.0587121f), z, c_); c_ = fma(vf(-4.9348022f), z, c_); c_ = fma(vf(1.0f), z, c_);
        const vi tiny = (vi)(__builtin_elementwise_abs(s1) < 1e-6f); const vf q = 0.1f / (vf)(((vi)s1 & ~tiny) | ((vi)vf(1.0f) & tiny));
        const vf k2 = ki * ki, ks = ki * kr;                                 // the quotient is sin^2(pi K c) cos(pi c) / sin(pi c) + sin(pi K c) cos(pi K c); whole turns of c cancel in it
        const vf v = fma(ks * 0.1f, k2 * c_, q), s2 = 2.0f * s1 * c_, c2 = fma(vf(1.0f), s1 * s1, vf(-2.0f)), e4 = (vf)((vi)v & ~tiny);
        const vf r = fma(kr * dr, ki, -di); ki = fma(kr * di, ki, dr); kr = r;
#if PRD_FP16
        if (h) { e.hi = e4; wc.hi = c2; ws.hi = s2; } else { e.lo = e4; wc.lo = c2; ws.lo = s2; }
#else
        e = e4; wc = c2; ws = s2;
#endif
      }
      const vr n = loadr(nz + t), c = narrow(wc), s = narrow(ws), two = vr((real)2);
      store(o[0] + t, narrow(e)); store(o[2] + t, n * c); store(o[3] + t, n * s); store(o[4] + t, n * fma(vr((real)1), s * s, -two)); store(o[5] + t, n * (two * s * c));     // double angle
    }
    for (int k = 0; k < 6; k++) if (k != 1) memcpy(sig_[k] + at, o[k], kHop * sizeof(real));
  }

  static bool is_voiced(float f) { return f > 10; }
  bool voiced(int b) const { for (int i = std::max(0, 4 * b - 2); i < std::min(n_, 4 * b + 5); i++) if (is_voiced(f0_[i])) return true; return false; }

  // --- main transform --------------------------------------------------------------------------------------------------------
  // Gathers the network outputs of the batch's eight frames: par_[parameter][frame].
  template <class R> void gather(int b, const R& row, const real** rows) {
    for (int l = 0; l < 8; l++) { const int j = std::min(b * kBatch + l, 2 * n_ - 1); rows[l] = row(j / 2) + (j & 1) * kRow; }
  }
  static void load_params(const real* const* rows, int first, int count, real (*out)[8]) {
    for (int p = 0; p < count; p += VR) for (int h = 0; h < 8; h += VR) {
      const real* q[VR]; vr o[VR]; for (int l = 0; l < VR; l++) q[l] = rows[h + l] + first + p;
      transpose(q, o); for (int i = 0; i < VR; i++) store(out[p + i] + h, o[i]);
    }
  }
  PRD_INLINE vr param(int c, int bin, int h) const { const real* p = par_[c * kG + idx_[bin]] + h; const vr a = loadr(p); return fma(a, loadr(p + 8) - a, vr(frac_[bin])); }

  // Multiplies by e^x, x <= 6. In half precision the factor is kept as a mantissa and a float power of two, so that very quiet
  // values survive. The exponent n + 127 sits in the low byte of the sum (see vmath.h); shifted to the top of a 16-bit lane with
  // 16 zero bits below, it is the float 2^n.
  struct Gain {
#if PRD_FP16
    vr mantissa; vrf power;
    PRD_INLINE explicit Gain(vr x) {
      x = vmin(vmax(x, vr(-80.0f16)), vr(6.0f16)); const vr m = fma(vr(kMagic + 127), x, vr(1.4427f16)), n = m - (kMagic + 127), r = fma(fma(x, n, vr(-0.6931f16)), n, vr(-4.7e-5f16));
      mantissa = fma(vr(0.99993f16), r, fma(vr(1.0002f16), r, fma(vr(0.505f16), r, vr(0.16567f16)))); const vh e = (vh)m << (int16_t)7, o = 0;
      power.lo = (vf)__builtin_shufflevector(o, e, 0, 8, 1, 9, 2, 10, 3, 11); power.hi = (vf)__builtin_shufflevector(o, e, 4, 12, 5, 13, 6, 14, 7, 15);
    }
    PRD_INLINE vrf operator*(vr v) const { return widen(mantissa * v) * power; }
#else
    vrf factor;
    PRD_INLINE explicit Gain(vr x) : factor(vexp(vmin(x, vr(6.0f)))) {}
    PRD_INLINE vrf operator*(vr v) const { return factor * v; }
#endif
  };

  template <class R> void voiced_batch(int b, const R& row) {
    PROFILE("7 voiced batch");
    const real* rows[8]; gather(b, row, rows); load_params(rows, 0, kC * kG, par_);
    alignas(16) float turn[8]; for (int l = 0; l < 8; l++) { const float f = std::max(f0_[std::min(b * 4 + l / 2, n_ - 1)], 60.0f); turn[l] = 40.0f / f * std::tanh((float)rows[l][kRow - 1]); }   // delay of the pulse: phase per bin, in half turns
    for (int h = 0; h < 8; h += VR) {
      const Cx<vr>* z[3];
      for (int k = 0; k < 3; k++) {                                          // two real signals per complex transform
        PROFILE("v.forward");
        Cx<vr>* w = work_[k]; const real *p[VR], *q[VR]; vr o[VR];
        for (int l = 0; l < VR; l++) { p[l] = sig_[2 * k] + kPre - 300 + (h + l) * kHop; q[l] = sig_[2 * k + 1] + kPre - 300 + (h + l) * kHop; }
        for (int t = 0; t < kN; t += VR) {
          const vr m = loadr(win_ + t); transpose(p, o); for (int i = 0; i < VR; i++) w[t + i].r = o[i] * m[i];
          transpose(q, o); for (int i = 0; i < VR; i++) w[t + i].i = o[i] * m[i];
          for (int l = 0; l < VR; l++) { p[l] += VR; q[l] += VR; }
        }
        z[k] = fft_.run(w, spare_); if (z[k] == spare_) { memcpy(w, spare_, sizeof work_[k]); z[k] = w; }
      }
      PROFILE("v.filter"); vr fine[2][16], coarse[2][kBins / 16 + 1];                             // e^(i pi turn bin) = coarse[bin / 16] * fine[bin % 16]
      auto turns = [&](float k, vr& c, vr& s) { vrf C, S; vf a, b; for (int j = 0; j < VR; j += 4) { vsincospi(loadf(turn + h + j) * k, a, b); part(S, j / 4) = a; part(C, j / 4) = b; } c = narrow(C); s = narrow(S); };
      for (int i = 0; i < 16; i++) turns((float)i, fine[0][i], fine[1][i]);
      for (int i = 0; i <= kBins / 16; i++) turns(16.0f * i, coarse[0][i], coarse[1][i]);
      for (int i = 0; i < kBins; i++) {
        const int j = i ? kN - i : 0;
        auto first = [&](int k) { return Cx<vr>{z[k][i].r + z[k][j].r, z[k][i].i - z[k][j].i}; };
        auto second = [&](int k) { return Cx<vr>{z[k][i].i + z[k][j].i, z[k][j].r - z[k][i].r}; };
        // harmonics: turned by the predicted phase (a unit vector) and by the pulse delay
        vr ur = param(1, i, h), ui = param(2, i, h); const vr m = vmin(rsqrt(fma(ur * ur, ui, ui)), vr((real)1e4)); ur = ur * m; ui = ui * m;
        const vr cr = coarse[0][i / 16], ci = coarse[1][i / 16], fr = fine[0][i % 16], fi = fine[1][i % 16], tr = fma(cr * fr, ci, -fi), ti = fma(cr * fi, ci, fr);
        const vr Hr = fma(ur * tr, ui, -ti), Hi = fma(ur * ti, ui, tr); const Cx<vr> E = first(0);
        // noise: plain, plus parts that pulse with the pitch
        Cx<vr> N = second(0); for (int k = 1; k < 3; k++) { const Cx<vr> c = first(k), s = second(k); const vr a = param(2 + 2 * k, i, h), d = param(3 + 2 * k, i, h); N.r = fma(fma(N.r, a, c.r), d, s.r); N.i = fma(fma(N.i, a, c.i), d, s.i); }
        const Gain gh(param(0, i, h)), gn(param(3, i, h));
        const vrf yr = gh * fma(E.r * Hr, E.i, -Hi) + gn * N.r, yi = gh * fma(E.r * Hi, E.i, Hr) + gn * N.i;
        if (VR == 8) put(i, part(yr, 0), part(yi, 0), part(yr, 1), part(yi, 1));
        else if (!h) { half_[i][0] = part(yr, 0); half_[i][1] = part(yi, 0); } else put(i, half_[i][0], half_[i][1], part(yr, 0), part(yi, 0));
      }
    }
    finish(b);
  }
#if PRD_FP16
  struct Half { vrf& v; int h; void operator=(vf x) { if (h) v.hi = x; else v.lo = x; } operator vf() const { return h ? vf(v.hi) : vf(v.lo); } };
  static PRD_INLINE Half part(vrf& v, int h) { return {v, h}; }
  static PRD_INLINE vf part(const vrf& v, int h) { return h ? vf(v.hi) : vf(v.lo); }
  static PRD_INLINE vr rsqrt(vr a) { float16x8_t r = vrsqrteq_f16(a); return vmulq_f16(r, vrsqrtsq_f16(vmulq_f16(a, r), r)); }
#else
  static PRD_INLINE vf& part(vrf& v, int) { return v; }
  static PRD_INLINE vf part(const vrf& v, int) { return v; }
  static PRD_INLINE vr rsqrt(vr a) { return 1.0f / __builtin_elementwise_sqrt(a); }
#endif
  // Spectra of frames 0-3 (a) and 4-7 (c) become the real and imaginary part of one inverse transform, which is a forward
  // transform with real and imaginary parts swapped.
  PRD_INLINE void put(int i, vf ar, vf ai, vf cr, vf ci) {
    if (i == 0 || i == kBins - 1) { inv_[0][i] = {cr, ar}; return; }
    inv_[0][i] = {ai + cr, ar - ci}; inv_[0][kN - i] = {cr - ai, ar + ci};
  }
  void finish(int b) {
    PROFILE("v.finish");
    const int have = std::min(kBatch, 2 * n_ + 1 - b * kBatch); const Cx<vf>* y = ifft_.run(inv_[0], inv_[1]);
    for (int t = 0; t < kN; t += 4) {
      const vf w = loadf(winout_ + t); vf o[8]; transpose4(y[t].i, y[t + 1].i, y[t + 2].i, y[t + 3].i, o); transpose4(y[t].r, y[t + 1].r, y[t + 2].r, y[t + 3].r, o + 4);
      for (int l = 0; l < have; l++) { float* d = ola_ + l * kHop + t; store(d, fma(loadf(d), o[l], w)); }
    }
  }

  // No pitch anywhere near: only the plain noise is left, and its gain is real, so two frames can share both transforms.
  template <class R> void noise_batch(int b, const R& row) {
    PROFILE("7 noise batch");
    const real* rows[8]; gather(b, row, rows); load_params(rows, 3 * kG, kG, par_ + 3 * kG); const real* x = sig_[1] + kPre - 300;
    for (int t = 0; t < kN; t++) { const float w = (float)win_[t]; const real* p = x + t; inv_[0][t] = {vf{(float)p[0], (float)p[kHop], (float)p[2 * kHop], (float)p[3 * kHop]} * w, vf{(float)p[4 * kHop], (float)p[5 * kHop], (float)p[6 * kHop], (float)p[7 * kHop]} * w}; }
    Cx<vf>* z = ifft_.run(inv_[0], inv_[1]);
    for (int i = 0; i < kBins; i++) {
      const vr one = vr((real)1); const vrf g = Gain(param(3, i, 0)) * one, k = VR == 8 ? g : Gain(param(3, i, 4)) * one; const vf a = part(g, 0), c = part(k, 1);
      pair_gain(z, i, kN, a, c);
    }
    if (z != inv_[0]) memcpy(inv_[0], z, sizeof inv_[0]);
    finish(b);
  }
  // z holds the transform of (first + i * second) / 2. Scales the two spectra by the real gains a and c, in place, and leaves the
  // result with real and imaginary parts swapped, ready for the inverse.
  template <class V> static PRD_INLINE void pair_gain(Cx<V>* z, int i, int n, V a, V c) {
    const int j = i ? n - i : 0; const V u = a + c, v = a - c; const Cx<V> p = z[i], q = z[j];
    z[i] = {fma(p.i * u, q.i, -v), fma(p.r * u, q.r, v)}; if (j != i) z[j] = {fma(q.i * u, p.i, -v), fma(q.r * u, p.r, v)};
  }

  // --- burst transform: the noise again, reversed in time and so independent of the first, through short windows; 16 frames per batch ---
  template <class B> void burst(int b, const B& row) {
    PROFILE("8 burst");
    const int j0 = b * 16, last = 4 * n_, base = b * kStep, have = std::min(16, last + 1 - j0); constexpr int P = 80;       // rev_[P + i] is sample base + i
    if (b) memmove(rev_, rev_ + kStep, 2 * P * sizeof(real));
    for (; madeb_ < n_ && madeb_ * kFrame < base + kStep; madeb_++) {          // block i of the reversed noise is block n-1-i backwards
      real t[kFrame]; noise(n_ - 1 - madeb_, t); real* d = rev_ + P + madeb_ * kFrame - base;
      for (int i = 0; i < kFrame; i++) d[i] = t[kFrame - 1 - i];
    }
    if (!b) for (int i = 1; i <= 75; i++) rev_[P - i] = rev_[P + i];
    if (madeb_ == n_) for (int t = S_; t < S_ + 75 && P + t - base < kRev; t++) rev_[P + t - base] = rev_[P + 2 * (S_ - 1) - t - base];
    alignas(64) real g[kGB][16];
    for (int h = 0; h < 16; h += VR) {
      const real* q[VR]; vr o[VR]; for (int l = 0; l < VR; l++) { const int j = std::min(j0 + h + l, last - 1); q[l] = row(j / 4) + (j & 3) * kGB; }
      for (int k = 0; k < kGB; k += VR) { transpose(q, o); for (int i = 0; i < VR; i++) store(g[k + i] + h, o[i]); for (int l = 0; l < VR; l++) q[l] += VR; }
    }
    for (int h = 0; h < 8; h += VR) {                                        // lane l holds frame h + l (real part) and h + l + 8 (imaginary part)
      const real *p[VR], *q[VR]; vr o[VR]; for (int l = 0; l < VR; l++) { p[l] = rev_ + P - 75 + (h + l) * kHopB; q[l] = p[l] + 8 * kHopB; }
      for (int t = 0; t < kNB; t += VR) {                                    // runs a little past 150: the buffers have room and the window is zero there
        const vr m = loadr(winb_ + t); transpose(p, o); for (int i = 0; i < VR; i++) burst_[0][t + i].r = o[i] * m[i];
        transpose(q, o); for (int i = 0; i < VR; i++) burst_[0][t + i].i = o[i] * m[i]; for (int l = 0; l < VR; l++) { p[l] += VR; q[l] += VR; }
      }
      Cx<vr>* z = fftb_.run(burst_[0], burst_[1]);
      for (int i = 0; i < kBinsB; i++) {
        const int k = idxb_[i]; auto G = [&](int s) { const vr a = loadr(g[k] + s); return vexp(vmin(fma(a, loadr(g[k + 1] + s) - a, vr(fracb_[i])), vr((real)0)) + (real)3.4657359); };     // + log(32); a gain above 1 would be clipped sound
        pair_gain(z, i, kNB, G(h), G(h + 8));
      }
      const Cx<vr>* y = fftb_.run(z, z == burst_[0] ? burst_[1] : burst_[0]);
      for (int t = 0; t < kNB; t += 4) {
        const vf w = loadf(winoutb_ + t); vf a[4], c[4], u[4], v[4]; float* d = ola_ + 300 - 75 + t + h * kHopB;
        for (int s = 0; s < VR; s += 4) {
          for (int i = 0; i < 4; i++) { const vrf e = widen(y[t + i].i), f = widen(y[t + i].r); a[i] = part(e, s / 4); c[i] = part(f, s / 4); }
          transpose4(a[0], a[1], a[2], a[3], u); transpose4(c[0], c[1], c[2], c[3], v);
          for (int l = 0; l < 4; l++) { float* e = d + (s + l) * kHopB; if (h + s + l < have) store(e, fma(loadf(e), u[l], w)); e += 8 * kHopB; if (h + s + l + 8 < have) store(e, fma(loadf(e), v[l], w)); }
        }
      }
    }
  }

  static constexpr int kRev = 80 + kStep + 160;
  const float *f0_ = nullptr, *noise_ = nullptr; int n_ = 0, S_ = 0, made_ = 0, madeb_ = 0, batch_ = 0; uint64_t seed_ = 0; double phase_ = 0;
  int16_t idx_[kBins], idxb_[kBinsB]; real frac_[kBins], fracb_[kBinsB]; float edge_[kHop];
  alignas(64) real win_[kN], winb_[kNB + 10] = {};                        // half the window: separating two signals takes a factor 1/2
  alignas(64) float winout_[kN], winoutb_[kNB + 2] = {};
  alignas(64) real sig_[6][kBuf + 8] = {}, rev_[kRev + 8] = {}, par_[kC * kG][8]; alignas(64) float ola_[kStep + kTail + 8];
  alignas(64) Cx<vr> work_[3][kN], spare_[kN], burst_[2][kNB + 2] = {}; Cx<vf> inv_[2][kN]; vf half_[kBins][2];
  Fft<vr, real, kN> fft_; Fft<vr, real, kNB> fftb_; Fft<vf, float, kN> ifft_;
};

}  // namespace PRD_NS
