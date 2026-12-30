// SPDX-License-Identifier: AGPL-3.0-or-later
// Vector maths. The half-precision versions keep only the terms that 11 bits can show.
#pragma once
#include "simd.h"

namespace PRD_NS {

// e^x for floats, relative error about 2e-7; x is clamped to [-87, 88].
PRD_INLINE vf vexp(vf x) {
  x = vmin(vmax(x, vf(-87.0f)), vf(88.0f));
  vf n = vround(x * 1.44269504f);
  vf r = fma(fma(x, n, vf(-0.693359375f)), n, vf(2.12194440e-4f));
  vf p = fma(vf(8.3333e-3f), r, vf(1.3888889e-3f));
  p = fma(vf(4.1666667e-2f), r, p); p = fma(vf(1.6666667e-1f), r, p); p = fma(vf(0.5f), r, p); p = fma(vf(1.0f), r, p); p = fma(vf(1.0f), r, p);
  vi e = (__builtin_convertvector(n, vi) + 127) << 23;
  return p * (vf)e;
}

#if PRD_FP16
// On Cortex-A7xx every conversion between number formats, and every rounding instruction, takes as long as four to eight
// multiply-adds. So rounding is done by adding 1.5 * 2^10, where the spacing of half-precision numbers is 1: the sum's low bits
// then are the integer.
typedef int16_t vh __attribute__((ext_vector_type(8)));
constexpr _Float16 kMagic = 1536;

// e^x in half precision, up to 10.39; anything below -10 gives 0.
PRD_INLINE vr vexp(vr x) {
  x = vmin(vmax(x, vr(-10.39f16)), vr(10.39f16));
  const vr m = fma(vr(kMagic + 15), x, vr(1.4427f16)), r = fma(x, m - (kMagic + 15), vr(-0.6931f16));
  const vr p = fma(vr(0.99993f16), r, fma(vr(1.0002f16), r, fma(vr(0.505f16), r, vr(0.16567f16))));
  return p * (vr)((vh)m << (int16_t)10);
}
// tanh(x / 2) = sign(x) * (1 - y) / (1 + y) with y = e^-|x|; the quotient is a polynomial in y (error 1e-3 at most, 3e-4 rms).
PRD_INLINE vr vtanh_half(vr x) {
  const vr y = vexp(-__builtin_elementwise_abs(x));
  vr p = fma(vr(0.86833f16), y, vr(-0.22184f16)); p = fma(vr(-1.56987f16), y, p); p = fma(vr(1.91726f16), y, p); p = fma(vr(-1.99389f16), y, p); p = fma(vr(0.99993f16), y, p);
  return __builtin_elementwise_copysign(p, x);
}
PRD_INLINE vr vsigmoid(vr x) { return fma(vr(0.5f16), vr(0.5f16), vtanh_half(x)); }
PRD_INLINE vr vtanh(vr x) { return vtanh_half(x + x); }

// GELU = x * (1/2 + c * P(c^2)), c = x clamped to where the normal distribution is all but complete (error 4e-4 rms, 5e-3 at most;
// tools/fit16c.py). First the erf form, then "gelu_new".
PRD_INLINE vr vgelu(vr x, float limit, float k0, float k1, float k2, float k3, float k4) {
  const vr c = vmin(vmax(x, vr((real)-limit)), vr((real)limit)), t = c * c;
  return x * fma(vr(0.5f16), c, fma(vr((real)k0), t, fma(vr((real)k1), t, fma(vr((real)k2), t, fma(vr((real)k3), t, vr((real)k4))))));
}
PRD_INLINE vr vgelu_erf(vr x) { return vgelu(x, 3.1875f, 0.39624f, -0.0617981f, 0.00734711f, -0.00049448f, 1.39475e-05f); }
PRD_INLINE vr vgelu_tanh(vr x) { return vgelu(x, 3.421875f, 0.394287f, -0.059967f, 0.00675964f, -0.000419378f, 1.06692e-05f); }
#else
PRD_INLINE vr vsigmoid(vr x) { return 1.0f / (1.0f + vexp(-x)); }
PRD_INLINE vr vtanh(vr x) { return fma(vr(-1.0f), vr(2.0f), vsigmoid(x + x)); }
// GELU written as x * sigmoid(x * P(x^2)): exact for the "gelu_new" form, a fit (error 7e-8) for the erf form.
PRD_INLINE vr vgelu_tanh(vr x) { const vr c = vmin(vmax(x, vr(-6.0f)), vr(6.0f)); return x * vsigmoid(c * fma(vr(1.5957691216f), c * c, vr(0.0713548162726f))); }
PRD_INLINE vr vgelu_erf(vr x) {
  static const float k[7] = {1.5957685f, 0.072668298f, -6.6053145e-05f, -0.00011054686f, 7.9481533e-06f, -2.6756714e-07f, 3.6278715e-09f};
  const vr c = vmin(vmax(x, vr(-6.0f)), vr(6.0f)), t = c * c; vr p = vr(k[6]); for (int i = 5; i >= 0; i--) p = fma(vr(k[i]), t, p);
  return x * vsigmoid(c * p);
}
#endif

// sin(pi x) and cos(pi x) for |x| up to a few thousand, absolute error about 1e-7.
PRD_INLINE void vsincospi(vf x, vf& s, vf& c) {
  vf n = vround(x + x), r = fma(x, n, vf(-0.5f)), t = r * r;                       // r in [-1/4, 1/4]
  vf a = fma(vf(2.550164f), t, vf(-0.5992645f)); a = fma(vf(-5.16771278f), t, a); a = r * fma(vf(3.14159265f), t, a);
  vf b = fma(vf(-1.33526277f), t, vf(0.2353306f)); b = fma(vf(4.05871213f), t, b); b = fma(vf(-4.93480220f), t, b); b = fma(vf(1.0f), t, b);
  vi q = __builtin_convertvector(n, vi), odd = (q & 1) << 31 >> 31;                // quadrant: swap, then flip signs
  vf ss = (vf)(((vi)a & ~odd) | ((vi)b & odd)), cc = (vf)(((vi)b & ~odd) | ((vi)a & odd));
  s = (vf)((vi)ss ^ ((q & 2) << 30)); c = (vf)((vi)cc ^ (((q + 1) & 2) << 30));
}

}  // namespace PRD_NS
