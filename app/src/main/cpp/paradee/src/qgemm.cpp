// SPDX-License-Identifier: AGPL-3.0-or-later
#include "qgemm.h"

namespace PRD_NS {

Isa g_isa = Isa::generic;

Range range_of(const real* x, size_t n) {
  vr lo = vr((real)0), hi = lo; size_t i = 0;
  for (; i + 2 * VR <= n; i += 2 * VR) { vr a = loadr(x + i), b = loadr(x + i + VR); lo = vmin(lo, vmin(a, b)); hi = vmax(hi, vmax(a, b)); }
  float l = 0, h = 0;
  for (int k = 0; k < VR; k++) { l = std::min(l, (float)lo[k]); h = std::max(h, (float)hi[k]); }
  for (; i < n; i++) { l = std::min(l, (float)x[i]); h = std::max(h, (float)x[i]); }
  // 253 steps, not 255: rounding must never leave the int8 range, because quantize() does not saturate
#if PRD_FP16
  const float inv = (float)(_Float16)std::min(253.0f / std::max(h - l, 1e-6f), 60000.0f);     // the multiplier exactly as quantize() applies it
#else
  const float inv = 253.0f / std::max(h - l, 1e-6f);
#endif
  return {1.0f / inv, inv, (int32_t)std::lround(-127.0f - l * inv)};
}

void quantize(const real* x, size_t n, Range r, int8_t* q) {
  size_t i = 0;                                                              // rounding by addition, see vmath.h: the low byte of the sum is the result
#if PRD_FP16
  const float16x8_t m = vdupq_n_f16((float16_t)r.inv), z = vdupq_n_f16((float16_t)(1536 + r.zero)); auto f = [&](size_t k) { return vreinterpretq_s8_f16(vfmaq_f16(z, loadr(x + k), m)); };
  for (; i + 16 <= n; i += 16) vst1q_s8(q + i, vuzp1q_s8(f(i), f(i + 8)));
  if (i + 8 <= n) { const int8x16_t v = f(i); vst1_s8(q + i, vget_low_s8(vuzp1q_s8(v, v))); i += 8; }
#else
  typedef int8_t vb __attribute__((ext_vector_type(16))); auto f = [&](size_t k) { return (vb)(fma(vf(12582912.0f + (float)r.zero), loadf(x + k), vf(r.inv))); };
  for (; i + 16 <= n; i += 16) {
    const vb a = __builtin_shufflevector(f(i), f(i + 4), 0, 4, 8, 12, 16, 20, 24, 28, -1, -1, -1, -1, -1, -1, -1, -1), b = __builtin_shufflevector(f(i + 8), f(i + 12), 0, 4, 8, 12, 16, 20, 24, 28, -1, -1, -1, -1, -1, -1, -1, -1);
    store(q + i, (vb)__builtin_shufflevector(a, b, 0, 1, 2, 3, 4, 5, 6, 7, 16, 17, 18, 19, 20, 21, 22, 23));
  }
#endif
  for (; i < n; i++) q[i] = (int8_t)std::max(-128L, std::min(127L, std::lrintf((float)x[i] * r.inv) + r.zero));
}

// Interleaves 8 rows, 8 bytes at a time, in pairs: [groups][row pair][2 rows][8 bytes]. Missing rows repeat the last one.
static void pack_rows(const int8_t* q, ptrdiff_t stride, int rows, int groups, int8_t* out) {
  const int8_t* p[8]; for (int r = 0; r < 8; r++) p[r] = q + stride * std::min(r, rows - 1);
  const int pairs = (rows + 1) / 2; int g = 0;
#if defined(__aarch64__)
  for (; g + 2 <= groups; g += 2, out += 32 * pairs)
    for (int k = 0; k < pairs; k++) {
      int64x2_t a = vreinterpretq_s64_s8(vld1q_s8(p[2 * k] + 8 * g)), b = vreinterpretq_s64_s8(vld1q_s8(p[2 * k + 1] + 8 * g));
      vst1q_s8(out + 16 * k, vreinterpretq_s8_s64(vzip1q_s64(a, b))); vst1q_s8(out + 16 * (pairs + k), vreinterpretq_s8_s64(vzip2q_s64(a, b)));
    }
#endif
  for (; g < groups; g++, out += 16 * pairs)
    for (int k = 0; k < pairs; k++) { memcpy(out + 16 * k, p[2 * k] + 8 * g, 8); memcpy(out + 16 * k + 8, p[2 * k + 1] + 8 * g, 8); }
}

struct Post { const float *scale, *bias, *wsum; const Range* r; int rstep; };   // how a tile becomes real numbers

template <int P> using Tile = void (*)(const int8_t* a, const int8_t* w, int groups, const Post& p, int rows, real* y, ptrdiff_t ys);

#if defined(__aarch64__)
// Turning sums into numbers. The sums start at the bit pattern of 1.5 * 2^23 instead of 0, so that, read as a float, each already
// is 1.5 * 2^23 + sum: exact below 2^22 (tools/convert.py sees to that) and no conversion instructions, which are slow.
constexpr int32_t kSumStart = 0x4B400000;
struct Finish {
  float32x4_t b0, b1, s0, s1, z0, z1, u0, u1, k0, k1;                        // bias, scale, weight sums; per range: what to subtract, what to multiply by
  PRD_INLINE explicit Finish(const Post& p) : b0(vld1q_f32(p.bias)), b1(vld1q_f32(p.bias + 4)), s0(vld1q_f32(p.scale)), s1(vld1q_f32(p.scale + 4)), z0(vld1q_f32(p.wsum)), z1(vld1q_f32(p.wsum + 4)) {}
  PRD_INLINE void range(const Range& r) {
    const float32x4_t m = vdupq_n_f32(12582912.0f); const float z = (float)r.zero;
    u0 = vfmaq_n_f32(m, z0, z); u1 = vfmaq_n_f32(m, z1, z); k0 = vmulq_n_f32(s0, r.scale); k1 = vmulq_n_f32(s1, r.scale);
  }
  PRD_INLINE void row(int32x4_t lo, int32x4_t hi, real* y) const {
    const float32x4_t a = vfmaq_f32(b0, vsubq_f32(vreinterpretq_f32_s32(lo), u0), k0), b = vfmaq_f32(b1, vsubq_f32(vreinterpretq_f32_s32(hi), u1), k1);
#if PRD_FP16
    vst1q_f16((float16_t*)y, vcvt_high_f16_f32(vcvt_f16_f32(a), b));
#else
    vst1q_f32(y, a); vst1q_f32(y + 4, b);
#endif
  }
};

template <int P> __attribute__((target("i8mm"))) static void tile_i8mm(const int8_t* a, const int8_t* w, int groups, const Post& p, int rows, real* y, ptrdiff_t ys) {
  int32x4_t acc[P][4];
#pragma clang loop unroll(full)
  for (int k = 0; k < P; k++) for (int j = 0; j < 4; j++) acc[k][j] = vdupq_n_s32(kSumStart);
  for (int g = 0; g < groups; g++, a += 16 * P, w += 64) {
    const int8x16_t w0 = vld1q_s8(w), w1 = vld1q_s8(w + 16), w2 = vld1q_s8(w + 32), w3 = vld1q_s8(w + 48);
#pragma clang loop unroll(full)
    for (int k = 0; k < P; k++) {
      const int8x16_t v = vld1q_s8(a + 16 * k);
      acc[k][0] = vmmlaq_s32(acc[k][0], v, w0); acc[k][1] = vmmlaq_s32(acc[k][1], v, w1);
      acc[k][2] = vmmlaq_s32(acc[k][2], v, w2); acc[k][3] = vmmlaq_s32(acc[k][3], v, w3);
    }
  }
  Finish f(p); f.range(p.r[0]); const Range* ranges = p.r; const int rstep = p.rstep;
#pragma clang loop unroll(full)
  for (int k = 0; k < P; k++) {
    auto z1 = [](int32x4_t u, int32x4_t v) { return vreinterpretq_s32_s64(vzip1q_s64(vreinterpretq_s64_s32(u), vreinterpretq_s64_s32(v))); };
    auto z2 = [](int32x4_t u, int32x4_t v) { return vreinterpretq_s32_s64(vzip2q_s64(vreinterpretq_s64_s32(u), vreinterpretq_s64_s32(v))); };
    if (rstep) f.range(ranges[2 * k]);
    f.row(z1(acc[k][0], acc[k][1]), z1(acc[k][2], acc[k][3]), y + 2 * k * ys);
    if (2 * k + 1 < rows) { if (rstep) f.range(ranges[2 * k + 1]); f.row(z2(acc[k][0], acc[k][1]), z2(acc[k][2], acc[k][3]), y + (2 * k + 1) * ys); }
  }
}

template <int P> __attribute__((target("dotprod"))) static void tile_dotprod(const int8_t* a, const int8_t* w, int groups, const Post& p, int rows, real* y, ptrdiff_t ys) {
  int32x4_t acc[2 * P][2];
#pragma clang loop unroll(full)
  for (int k = 0; k < 2 * P; k++) for (int j = 0; j < 2; j++) acc[k][j] = vdupq_n_s32(kSumStart);
  auto even = [](int8x16_t u, int8x16_t v) { return vreinterpretq_s8_s32(vuzp1q_s32(vreinterpretq_s32_s8(u), vreinterpretq_s32_s8(v))); };
  auto odd = [](int8x16_t u, int8x16_t v) { return vreinterpretq_s8_s32(vuzp2q_s32(vreinterpretq_s32_s8(u), vreinterpretq_s32_s8(v))); };
  for (int g = 0; g < groups; g++, a += 16 * P, w += 64) {
    const int8x16_t w0 = vld1q_s8(w), w1 = vld1q_s8(w + 16), w2 = vld1q_s8(w + 32), w3 = vld1q_s8(w + 48);
    const int8x16_t a0 = even(w0, w1), a1 = odd(w0, w1), b0 = even(w2, w3), b1 = odd(w2, w3);      // inputs 0-3 and 4-7 of four outputs each
#pragma clang loop unroll(full)
    for (int k = 0; k < P; k++) {
      const int8x16_t v = vld1q_s8(a + 16 * k);
      acc[2 * k][0] = vdotq_laneq_s32(vdotq_laneq_s32(acc[2 * k][0], a0, v, 0), a1, v, 1);
      acc[2 * k][1] = vdotq_laneq_s32(vdotq_laneq_s32(acc[2 * k][1], b0, v, 0), b1, v, 1);
      acc[2 * k + 1][0] = vdotq_laneq_s32(vdotq_laneq_s32(acc[2 * k + 1][0], a0, v, 2), a1, v, 3);
      acc[2 * k + 1][1] = vdotq_laneq_s32(vdotq_laneq_s32(acc[2 * k + 1][1], b0, v, 2), b1, v, 3);
    }
  }
  Finish f(p); f.range(p.r[0]);
#pragma clang loop unroll(full)
  for (int k = 0; k < 2 * P; k++) if (k < rows) { if (p.rstep) f.range(p.r[k]); f.row(acc[k][0], acc[k][1], y + k * ys); }
}
#endif

template <int P> static void tile_generic(const int8_t* a, const int8_t* w, int groups, const Post& p, int rows, real* y, ptrdiff_t ys) {
  for (int r = 0; r < rows; r++) {
    int32_t acc[8] = {};
    const int8_t* ar = a + 16 * (r / 2) + 8 * (r & 1);
#if defined(__SSE4_1__)
    __m128i s[4] = {}; const int8_t* wg = w;
    for (int g = 0; g < groups; g++, wg += 64) {
      const __m128i v = _mm_cvtepi8_epi16(_mm_loadl_epi64((const __m128i*)(ar + 16 * P * g)));
      for (int j = 0; j < 4; j++) {
        const __m128i m = _mm_loadu_si128((const __m128i*)(wg + 16 * j));
        s[j] = _mm_add_epi32(s[j], _mm_hadd_epi32(_mm_madd_epi16(v, _mm_cvtepi8_epi16(m)), _mm_madd_epi16(v, _mm_cvtepi8_epi16(_mm_srli_si128(m, 8)))));
      }
    }
    for (int j = 0; j < 4; j++) { alignas(16) int32_t t[4]; _mm_store_si128((__m128i*)t, s[j]); acc[2 * j] = t[0] + t[1]; acc[2 * j + 1] = t[2] + t[3]; }
#else
    for (int g = 0; g < groups; g++) for (int o = 0; o < 8; o++) for (int i = 0; i < 8; i++) acc[o] += ar[16 * P * g + i] * w[64 * g + 8 * o + i];
#endif
    const Range R = p.r[r * p.rstep];
    for (int o = 0; o < 8; o++) y[r * ys + o] = (real)(p.bias[o] + ((float)acc[o] - (float)R.zero * p.wsum[o]) * p.scale[o] * R.scale);
  }
}

template <int P> static Tile<P> pick() {
#if defined(__aarch64__)
  if (g_isa == Isa::i8mm) return tile_i8mm<P>;
  if (g_isa == Isa::dotprod) return tile_dotprod<P>;
#endif
  return tile_generic<P>;
}

static void run_tile(int pairs, const int8_t* a, const int8_t* w, int groups, const Post& p, int rows, real* y, ptrdiff_t ys) {
  switch (pairs) {
    case 1: return pick<1>()(a, w, groups, p, rows, y, ys);
    case 2: return pick<2>()(a, w, groups, p, rows, y, ys);
    case 3: return pick<3>()(a, w, groups, p, rows, y, ys);
    default: return pick<4>()(a, w, groups, p, rows, y, ys);
  }
}

void qgemm(const Linear& l, const float* bias, const int8_t* q, ptrdiff_t stride, const Range* ranges, bool one_range, int rows, real* y, ptrdiff_t ys, int8_t* tmp) {
  const int groups = (l.in + 7) / 8, rstep = one_range ? 0 : 1; tmp = align64(tmp);
  for (int r0 = 0; r0 < rows; r0 += 32) {                    // 32 rows stay in the L1 cache while the weights stream past
    const int n = std::min(32, rows - r0);
    for (int r = 0; r < n; r += 8) pack_rows(q + (r0 + r) * stride, stride, std::min(8, n - r), groups, tmp + r * groups * 8);
    for (int o = 0; o < l.out; o += 8) {
      const Post p0 = {l.s + o, bias + o, l.z + o, ranges, rstep}; const int8_t* w = l.w + (size_t)o * groups * 8;
      for (int r = 0; r < n; r += 8) {
        Post p = p0; p.r += (r0 + r) * rstep; const int m = std::min(8, n - r); real* yr = y + (r0 + r) * ys + o;
        if (o + 8 <= l.out) run_tile((m + 1) / 2, tmp + r * groups * 8, w, groups, p, m, yr, ys);
        else {
          real t[64]; run_tile((m + 1) / 2, tmp + r * groups * 8, w, groups, p, m, t, 8);
          for (int i = 0; i < m; i++) memcpy(yr + i * ys, t + 8 * i, (l.out - o) * sizeof(real));
        }
      }
    }
  }
}

#if defined(__aarch64__)
__attribute__((target("dotprod"))) static void gemv_dotprod(const int8_t* w, const float* s, int out, int in, const int8_t* q, float qs, const real* add, real* y) {
  const int groups = (in + 3) / 4;
  for (int o = 0; o < out; o += 48) {
    int32x4_t acc[12];
#pragma clang loop unroll(full)
    for (int j = 0; j < 12; j++) acc[j] = vdupq_n_s32(kSumStart);
    int g = 0;
    for (; g + 4 <= groups; g += 4, w += 768) {
      const int8x16_t v = vld1q_s8(q + 4 * g);
#pragma clang loop unroll(full)
      for (int j = 0; j < 12; j++) {
        const int8_t* c = w + 16 * j;
        acc[j] = vdotq_laneq_s32(vdotq_laneq_s32(vdotq_laneq_s32(vdotq_laneq_s32(acc[j], vld1q_s8(c), v, 0), vld1q_s8(c + 192), v, 1), vld1q_s8(c + 384), v, 2), vld1q_s8(c + 576), v, 3);
      }
    }
    for (; g < groups; g++, w += 192) { const int8x16_t v = vreinterpretq_s8_s32(vld1q_dup_s32((const int32_t*)(q + 4 * g))); for (int j = 0; j < 12; j++) acc[j] = vdotq_s32(acc[j], vld1q_s8(w + 16 * j), v); }
#pragma clang loop unroll(full)
    for (int j = 0; j < 12; j += 2) {
      const float32x4_t m = vdupq_n_f32(12582912.0f), a = vmulq_n_f32(vmulq_f32(vsubq_f32(vreinterpretq_f32_s32(acc[j]), m), vld1q_f32(s + o + 4 * j)), qs), b = vmulq_n_f32(vmulq_f32(vsubq_f32(vreinterpretq_f32_s32(acc[j + 1]), m), vld1q_f32(s + o + 4 * j + 4)), qs);
#if PRD_FP16
      vst1q_f16((float16_t*)y + o + 4 * j, vaddq_f16(vld1q_f16((const float16_t*)add + o + 4 * j), vcvt_high_f16_f32(vcvt_f16_f32(a), b)));
#else
      vst1q_f32(y + o + 4 * j, vaddq_f32(vld1q_f32(add + o + 4 * j), a)); vst1q_f32(y + o + 4 * j + 4, vaddq_f32(vld1q_f32(add + o + 4 * j + 4), b));
#endif
    }
  }
}
#endif

void qgemv(const int8_t* w, const float* s, int out, int in, const real* x, const real* add, real* y) {
  // The input is an LSTM state, always inside (-1, 1): a symmetric range from its largest value.
  float m = 0; { vr a = vr((real)0); int i = 0; for (; i + VR <= in; i += VR) { vr v = loadr(x + i); a = vmax(a, vmax(v, -v)); } for (int k = 0; k < VR; k++) m = std::max(m, (float)a[k]); for (; i < in; i++) m = std::max(m, std::fabs((float)x[i])); }
  Range r; r.inv = 126.0f / std::max(m, 2e-3f); r.inv = (float)(real)r.inv; r.scale = 1.0f / r.inv; r.zero = 0;
  alignas(16) int8_t q[1024 + 16]; quantize(x, in, r, q); for (int i = in; i < round_up(in, 16); i++) q[i] = 0;
#if defined(__aarch64__)
  if (g_isa != Isa::generic) return gemv_dotprod(w, s, out, in, q, r.scale, add, y);
#endif
  const int groups = (in + 3) / 4;
  for (int o = 0; o < out; o += 48) {
    int32_t acc[48] = {};
#if defined(__SSE4_1__)
    __m128i v[12] = {};
    for (int g = 0; g < groups; g++, w += 192) {
      int32_t t; memcpy(&t, q + 4 * g, 4); const __m128i a = _mm_cvtepi8_epi16(_mm_set1_epi32(t));
      for (int j = 0; j < 12; j++) {
        const __m128i c = _mm_loadu_si128((const __m128i*)(w + 16 * j));
        v[j] = _mm_add_epi32(v[j], _mm_hadd_epi32(_mm_madd_epi16(a, _mm_cvtepi8_epi16(c)), _mm_madd_epi16(a, _mm_cvtepi8_epi16(_mm_srli_si128(c, 8)))));
      }
    }
    for (int j = 0; j < 12; j++) _mm_storeu_si128((__m128i*)(acc + 4 * j), v[j]);
#else
    for (int g = 0; g < groups; g++, w += 192) for (int j = 0; j < 48; j++) for (int i = 0; i < 4; i++) acc[j] += w[4 * j + i] * q[4 * g + i];
#endif
    for (int j = 0; j < 48; j++) y[o + j] = (real)((float)add[o + j] + (float)acc[j] * s[o + j] * r.scale);
  }
}

void fgemv(const float* w, int out, int in, const real* x, const real* add, real* y) {
  for (int o = 0; o < out; o++, w += in) { float a = (float)add[o]; for (int i = 0; i < in; i++) a += w[i] * (float)x[i]; y[o] = (real)a; }
}

}  // namespace PRD_NS
