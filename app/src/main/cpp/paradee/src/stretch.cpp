// SPDX-License-Identifier: AGPL-3.0-or-later
#include "stretch.h"
#include <algorithm>
#include <cmath>

namespace prd {
namespace {

constexpr int kHop = 480, kPiece = 2 * kHop;   // 20 ms out for every piece; neighbours overlap by half
constexpr int kReach = 300;                    // a period of an 80 Hz voice, so that there is always a matching place
constexpr int kStep = 4;                       // the search looks at every 4th sample and shift first, then refines

// How alike a[0..kPiece) and b[0..kPiece) are: their product sum over the size of b.
float likeness(const float* a, const float* b, int step) {
  float ab = 0, bb = 1e-6f;
  for (int i = 0; i < kPiece; i += step) { ab += a[i] * b[i]; bb += b[i] * b[i]; }
  return ab / std::sqrt(bb);
}

}  // namespace

std::vector<float> stretch(const std::vector<float>& x, double rate) {
  const int n = int(x.size());
  if (!(rate > 1.001) || n < 2 * kPiece) return x;
  std::vector<float> in(size_t(n) + 2 * (kPiece + kReach), 0.0f);                              // silence at both ends keeps every read inside
  const int pad = kPiece + kReach; std::copy(x.begin(), x.end(), in.begin() + pad);
  float window[kPiece]; for (int i = 0; i < kPiece; i++) window[i] = 0.5f - 0.5f * std::cos(2 * float(M_PI) * (i + 0.5f) / kPiece);
  const int length = int(n / rate); std::vector<float> out(size_t(length) + 2 * kPiece, 0.0f);

  int from = pad - kHop;                                                                       // where the piece just laid down began
  for (int k = 0; k * kHop < length + kHop; k++) {
    const int want = pad - kHop + int(std::lround(k * kHop * rate)); if (want > n + pad) break;
    int best = want;
    if (k) {
      const float* next = &in[std::min(from + kHop, n + pad)];                                 // what would follow if nothing were cut
      float top = -1e30f; int coarse = 0;
      for (int d = -kReach; d <= kReach; d += kStep) { const int at = want + d; if (at < 0 || at + kPiece > int(in.size())) continue; const float s = likeness(next, &in[at], kStep); if (s > top) top = s, coarse = d; }
      top = -1e30f;
      for (int d = coarse - kStep + 1; d < coarse + kStep; d++) { const int at = want + d; if (at < 0 || at + kPiece > int(in.size())) continue; const float s = likeness(next, &in[at], 1); if (s > top) top = s, best = at; }
    }
    float* to = &out[size_t(k) * kHop]; const float* piece = &in[best];
    for (int i = 0; i < kPiece; i++) to[i] += window[i] * piece[i];
    from = best;
  }
  return {out.begin() + kHop, out.begin() + kHop + length};
}

}  // namespace prd
