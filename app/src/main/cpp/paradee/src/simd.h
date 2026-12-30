// SPDX-License-Identifier: AGPL-3.0-or-later
// Small vector layer. The engine is compiled several times: with `real` = half precision on ARMv8.2 and later, and with
// `real` = float everywhere else. Clang's vector extensions cover the arithmetic, so most code is written once.
#pragma once
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <cmath>
#include <algorithm>
#if defined(__aarch64__)
#include <arm_neon.h>
#elif defined(__SSE4_1__)
#include <smmintrin.h>
#endif

#ifndef PRD_NS
#error "PRD_NS (namespace of this build variant) must be defined"
#endif
#define PRD_INLINE inline __attribute__((always_inline))

namespace PRD_NS {

typedef float vf __attribute__((ext_vector_type(4)));      // 4 floats: signal processing
typedef int32_t vi __attribute__((ext_vector_type(4)));
constexpr int VF = 4;

#if PRD_FP16
typedef _Float16 real;                                      // network activations
constexpr int VR = 8;
#else
typedef float real;
constexpr int VR = 4;
#endif
typedef real vr __attribute__((ext_vector_type(VR)));
typedef float vrf __attribute__((ext_vector_type(VR)));     // the same lanes as vr, widened to float

template <class V, class T> PRD_INLINE V load(const T* p) { V v; memcpy(&v, p, sizeof v); return v; }
template <class V, class T> PRD_INLINE void store(T* p, V v) { memcpy(p, &v, sizeof v); }
PRD_INLINE vr loadr(const real* p) { return load<vr>(p); }
PRD_INLINE vf loadf(const float* p) { return load<vf>(p); }
template <class V> PRD_INLINE V vmin(V a, V b) { return __builtin_elementwise_min(a, b); }
template <class V> PRD_INLINE V vmax(V a, V b) { return __builtin_elementwise_max(a, b); }
template <class V> PRD_INLINE V vround(V a) { return __builtin_elementwise_roundeven(a); }
PRD_INLINE vrf widen(vr a) { return __builtin_convertvector(a, vrf); }
PRD_INLINE vr narrow(vrf a) { return __builtin_convertvector(a, vr); }

// a + b * c. Fused on ARM (-ffp-contract=fast), two operations on baseline x86.
template <class V> PRD_INLINE V fma(V a, V b, V c) { return a + b * c; }

#if defined(__aarch64__)
PRD_INLINE float hsum(vf a) { return vaddvq_f32(a); }
#else
PRD_INLINE float hsum(vf a) { return a[0] + a[1] + a[2] + a[3]; }
#endif
#if PRD_FP16
PRD_INLINE float hsum(vrf a) { return hsum(vf(a.lo) + vf(a.hi)); }
#endif

// out[t] = {p[0][t], p[1][t], ...}: VR rows of VR values, transposed.
#if PRD_FP16
PRD_INLINE void transpose(const real* const* p, vr* o) {
  vr a[8], b[8]; for (int i = 0; i < 8; i++) a[i] = loadr(p[i]);
  for (int i = 0; i < 4; i++) { b[2 * i] = __builtin_shufflevector(a[i], a[i + 4], 0, 8, 1, 9, 2, 10, 3, 11); b[2 * i + 1] = __builtin_shufflevector(a[i], a[i + 4], 4, 12, 5, 13, 6, 14, 7, 15); }
  // b[0..1] rows 0,4  b[2..3] rows 1,5  b[4..5] rows 2,6  b[6..7] rows 3,7
  vr c[8]; for (int h = 0; h < 2; h++) for (int i = 0; i < 2; i++) { c[4 * h + 2 * i] = __builtin_shufflevector(b[h + 2 * i], b[h + 2 * i + 4], 0, 8, 1, 9, 2, 10, 3, 11); c[4 * h + 2 * i + 1] = __builtin_shufflevector(b[h + 2 * i], b[h + 2 * i + 4], 4, 12, 5, 13, 6, 14, 7, 15); }
  for (int h = 0; h < 2; h++) for (int i = 0; i < 2; i++) { o[4 * h + 2 * i] = __builtin_shufflevector(c[4 * h + i], c[4 * h + i + 2], 0, 8, 1, 9, 2, 10, 3, 11); o[4 * h + 2 * i + 1] = __builtin_shufflevector(c[4 * h + i], c[4 * h + i + 2], 4, 12, 5, 13, 6, 14, 7, 15); }
}
#endif
PRD_INLINE void transpose4(vf a, vf b, vf c, vf d, vf* o) {
  const vf p = __builtin_shufflevector(a, c, 0, 4, 1, 5), q = __builtin_shufflevector(a, c, 2, 6, 3, 7), r = __builtin_shufflevector(b, d, 0, 4, 1, 5), s = __builtin_shufflevector(b, d, 2, 6, 3, 7);
  o[0] = __builtin_shufflevector(p, r, 0, 4, 1, 5); o[1] = __builtin_shufflevector(p, r, 2, 6, 3, 7); o[2] = __builtin_shufflevector(q, s, 0, 4, 1, 5); o[3] = __builtin_shufflevector(q, s, 2, 6, 3, 7);
}
#if !PRD_FP16
PRD_INLINE void transpose(const real* const* p, vr* o) { transpose4(loadr(p[0]), loadr(p[1]), loadr(p[2]), loadr(p[3]), o); }
#endif

template <class T> PRD_INLINE T* align64(T* p) { return (T*)(((uintptr_t)p + 63) & ~(uintptr_t)63); }
constexpr int round_up(int n, int m) { return (n + m - 1) / m * m; }

}  // namespace PRD_NS
