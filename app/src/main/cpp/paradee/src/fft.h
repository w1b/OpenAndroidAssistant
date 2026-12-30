// SPDX-License-Identifier: AGPL-3.0-or-later
// Mixed-radix Stockham FFT over vectors: one call transforms as many signals as V has lanes, so there are no shuffles.
#pragma once
#include "simd.h"

namespace PRD_NS {

template <class V> struct Cx { V r, i; };
template <class V> PRD_INLINE Cx<V> operator+(Cx<V> a, Cx<V> b) { return {a.r + b.r, a.i + b.i}; }
template <class V> PRD_INLINE Cx<V> operator-(Cx<V> a, Cx<V> b) { return {a.r - b.r, a.i - b.i}; }
template <class V> PRD_INLINE Cx<V> mulmi(Cx<V> a) { return {a.i, -a.r}; }                       // times -i

template <class V, class T, int N> class Fft {
 public:
  Fft() {
    int n = N, k = 0; stages_ = 0;
    for (int r : {4, 6, 5, 5}) {
      if (n % r) continue;
      radix_[stages_++] = r; const int m = n / r;
      for (int p = 0; p < m; p++) for (int j = 1; j < r; j++) { const double a = -2 * M_PI * p * j / n; tw_[k++] = (T)std::cos(a); tw_[k++] = (T)std::sin(a); }
      n = m;
    }
  }
  // Forward transform of x (destroyed); y is scratch of the same size. Returns whichever of the two holds the result.
  Cx<V>* run(Cx<V>* x, Cx<V>* y) const {
    int n = N, s = 1; const T* tw = tw_;
    for (int k = 0; k < stages_; k++) {
      const int r = radix_[k], m = n / r;
      switch (r) { case 4: pass<4>(x, y, m, s, tw); break; case 5: pass<5>(x, y, m, s, tw); break; default: pass<6>(x, y, m, s, tw); }
      tw += 2 * m * (r - 1); n = m; s *= r; std::swap(x, y);
    }
    return x;
  }

 private:
  static PRD_INLINE void dft3(Cx<V> a, Cx<V> b, Cx<V> c, Cx<V>* o0, Cx<V>* o1, Cx<V>* o2) {
    const Cx<V> t = b + c, d = mulmi(b - c); const V h = V((T)-0.5), q = V((T)0.86602540378443865);
    const Cx<V> u = {fma(a.r, t.r, h), fma(a.i, t.i, h)};
    *o0 = a + t; *o1 = {fma(u.r, d.r, q), fma(u.i, d.i, q)}; *o2 = {fma(u.r, d.r, -q), fma(u.i, d.i, -q)};
  }
  template <int R> static PRD_INLINE void dft(const Cx<V>* a, Cx<V>* o) {
    if constexpr (R == 4) {
      const Cx<V> p = a[0] + a[2], q = a[0] - a[2], r = a[1] + a[3], s = mulmi(a[1] - a[3]);
      o[0] = p + r; o[1] = q + s; o[2] = p - r; o[3] = q - s;
    } else if constexpr (R == 5) {
      const V c1 = V((T)0.30901699437494742), c2 = V((T)-0.80901699437494742), s1 = V((T)0.95105651629515357), s2 = V((T)0.58778525229247313);
      const Cx<V> p1 = a[1] + a[4], m1 = mulmi(a[1] - a[4]), p2 = a[2] + a[3], m2 = mulmi(a[2] - a[3]);
      const Cx<V> u = {fma(fma(a[0].r, p1.r, c1), p2.r, c2), fma(fma(a[0].i, p1.i, c1), p2.i, c2)}, v = {fma(fma(a[0].r, p1.r, c2), p2.r, c1), fma(fma(a[0].i, p1.i, c2), p2.i, c1)};
      const Cx<V> x = {fma(m1.r * s1, m2.r, s2), fma(m1.i * s1, m2.i, s2)}, y = {fma(m1.r * s2, m2.r, -s1), fma(m1.i * s2, m2.i, -s1)};
      o[0] = a[0] + p1 + p2; o[1] = u + x; o[4] = u - x; o[2] = v + y; o[3] = v - y;
    } else {
      Cx<V> e[3], d[3]; dft3(a[0] + a[3], a[2] + a[5], a[4] + a[1], &e[0], &e[1], &e[2]);         // prime-factor split 6 = 2 x 3
      dft3(a[0] - a[3], a[2] - a[5], a[4] - a[1], &d[0], &d[1], &d[2]);
      o[0] = e[0]; o[4] = e[1]; o[2] = e[2]; o[3] = d[0]; o[1] = d[1]; o[5] = d[2];
    }
  }
  template <int R> static void pass(const Cx<V>* __restrict x, Cx<V>* __restrict y, int m, int s, const T* tw) {
    for (int p = 0; p < m; p++, tw += 2 * (R - 1)) {
      for (int q = 0; q < s; q++) {
        Cx<V> a[R], o[R];
#pragma clang loop unroll(full)
        for (int j = 0; j < R; j++) a[j] = x[q + s * (p + m * j)];
        dft<R>(a, o); y[q + s * R * p] = o[0];
#pragma clang loop unroll(full)
        for (int j = 1; j < R; j++) {
          if (m > 1) { const V c = V(tw[2 * j - 2]), d = V(tw[2 * j - 1]); y[q + s * (R * p + j)] = {fma(o[j].r * c, o[j].i, -d), fma(o[j].i * c, o[j].r, d)}; }
          else y[q + s * (R * p + j)] = o[j];
        }
      }
    }
  }
  int stages_, radix_[4]; T tw_[2 * 1024];
};

}  // namespace PRD_NS
