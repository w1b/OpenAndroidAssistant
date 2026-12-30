// SPDX-License-Identifier: AGPL-3.0-or-later
// Matrix products with int8 weights: activations are quantised on the fly (asymmetric int8, one range per row or per call),
// multiplied with exact integer arithmetic, and the result is scaled back to `real`. All kernels (i8mm, dotprod, plain C++)
// read the same packed weights and give the same integers, so every CPU produces the same result up to rounding.
#pragma once
#include "simd.h"

namespace PRD_NS {

// out = in * w + b. Weights are packed in panels of 8 outputs (see tools/convert.py, pack8).
struct Linear {
  int in = 0, out = 0;
  const int8_t* w = nullptr;      // [out/8][in/8][8 outputs][8 inputs]
  const float* wf = nullptr;      // reference mode only: [out][in], used when w is null
  const float* s = nullptr;       // scale per output
  const float* z = nullptr;       // sum of the weights per output, to undo the zero point
  const float* b = nullptr;       // bias per output
};

struct Range { float scale, inv; int32_t zero; };    // q = round(x * inv) + zero

enum class Isa { generic, dotprod, i8mm };
extern Isa g_isa;                                    // set once at start-up

Range range_of(const real* x, size_t n);             // smallest range holding 0 and all of x
void quantize(const real* x, size_t n, Range r, int8_t* q);

// Rows of quantised input: row i starts at q + i * stride and may be read up to round_up(in, 8) bytes.
void qgemm(const Linear& l, const float* bias, const int8_t* q, ptrdiff_t stride, const Range* ranges, bool one_range, int rows, real* y, ptrdiff_t ystride, int8_t* tmp);
constexpr size_t kQgemmTmp(int in) { return size_t(round_up(in, 8)) * 32 + 64; }

// Recurrent matrix [out, in] times one vector, for the LSTMs. Panels of 48 outputs (packr). y gets `out` values (a multiple of 48).
void qgemv(const int8_t* w, const float* s, int out, int in, const real* x, const real* add, real* y);
void fgemv(const float* w, int out, int in, const real* x, const real* add, real* y);

}  // namespace PRD_NS
