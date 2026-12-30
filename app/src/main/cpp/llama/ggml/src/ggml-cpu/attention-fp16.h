#pragma once

// Attention for Arm CPUs with fp16, included by ops.cpp: f16 keys and values, no bias. Query heads that share a
// key/value head are computed together, so the cache is read once for all of them, and all the arithmetic on it is f16.
//
// The work is split into units: up to FA16_ROWS queries (a row is one token's query for one head) x a range of cells.
// With few tokens there are too few queries to go around, so the cells are split too, and the partial results combined.

#if defined(__ARM_NEON) && defined(__ARM_FEATURE_FP16_VECTOR_ARITHMETIC)
#define GGML_FA16 1

static constexpr int64_t FA16_ROWS  = 32;
static constexpr int64_t FA16_CELLS = 64; // keys, then values, of one block fit in L1

struct ggml_fa16_plan {
    int64_t heads_per_kv, tokens_per_unit, row_groups, splits, cells_per_split;
    size_t  partial_size; // of one unit: base and sum of each row, then its values
    size_t  scratch_size; // of one thread
    size_t  size(int nth) const { return nth * scratch_size + (splits > 1 ? row_groups * splits * partial_size : 0) + 64; }
};

static bool ggml_fa16_supported(const ggml_tensor * dst) {
    const ggml_tensor * q = dst->src[0], * k = dst->src[1], * v = dst->src[2], * mask = dst->src[3];
    return q->type == GGML_TYPE_F32 && k->type == GGML_TYPE_F16 && v->type == GGML_TYPE_F16 &&
           (mask == nullptr || (mask->type == GGML_TYPE_F16 && mask->ne[2] == 1 && mask->ne[3] == 1)) &&
           dst->src[4] == nullptr && dst->src[5] == nullptr && dst->src[6] == nullptr &&
           q->ne[3] == 1 && k->ne[3] == 1 && v->ne[3] == 1 && k->ne[2] == v->ne[2] && q->ne[2] % k->ne[2] == 0 &&
           (q->ne[2] / k->ne[2]) % 4 == 0 && q->ne[2] / k->ne[2] <= FA16_ROWS &&
           q->ne[0] % 8 == 0 && v->ne[0] % 32 == 0 && q->nb[0] == 4 && k->nb[0] == 2 && v->nb[0] == 2 &&
           ggml_get_op_params_f32(dst, 1) == 0.0f && ggml_get_op_params_f32(dst, 2) == 0.0f;
}

static ggml_fa16_plan ggml_fa16_get_plan(const ggml_tensor * dst, int nth) {
    const ggml_tensor * q = dst->src[0], * k = dst->src[1], * v = dst->src[2];
    ggml_fa16_plan p;
    p.heads_per_kv    = q->ne[2] / k->ne[2];
    p.tokens_per_unit = FA16_ROWS / p.heads_per_kv;
    p.row_groups      = k->ne[2] * ((q->ne[1] + p.tokens_per_unit - 1) / p.tokens_per_unit);
    // enough units that a slow core doesn't hold up the rest
    const int64_t wanted = nth == 1 ? 1 : (16 * nth + p.row_groups - 1) / p.row_groups;
    p.splits          = std::max<int64_t>(1, std::min<int64_t>(wanted, k->ne[1] / (4 * FA16_CELLS)));
    p.cells_per_split = GGML_PAD((k->ne[1] + p.splits - 1) / p.splits, FA16_CELLS);
    p.partial_size    = GGML_PAD(FA16_ROWS * (2 + v->ne[0]) * sizeof(float), 64);
    p.scratch_size    = GGML_PAD(FA16_ROWS * (q->ne[0] * 2 + v->ne[0] * 2 + FA16_CELLS * 6) + FA16_CELLS * (k->ne[0] + v->ne[0]) * 2 + p.partial_size, 64) + 64;
    return p;
}

// scores[row][cell] of 4 queries x 4 keys
static inline void ggml_fa16_score_4x4(const float16_t * q, const float16_t * k, size_t k_stride, int64_t dk, float * s, int64_t s_stride) {
    float16x8_t a[4][4];
    for (auto & row : a) for (auto & x : row) x = vdupq_n_f16(0);
    for (int64_t i = 0; i < dk; i += 8) {
        const float16x8_t k0 = vld1q_f16(k + i), k1 = vld1q_f16(k + k_stride + i), k2 = vld1q_f16(k + 2 * k_stride + i), k3 = vld1q_f16(k + 3 * k_stride + i);
        for (int r = 0; r < 4; r++) {
            const float16x8_t x = vld1q_f16(q + r * dk + i);
            a[r][0] = vfmaq_f16(a[r][0], x, k0);
            a[r][1] = vfmaq_f16(a[r][1], x, k1);
            a[r][2] = vfmaq_f16(a[r][2], x, k2);
            a[r][3] = vfmaq_f16(a[r][3], x, k3);
        }
    }
    for (int r = 0; r < 4; r++) {
        const float16x8_t t = vpaddq_f16(vpaddq_f16(a[r][0], a[r][1]), vpaddq_f16(a[r][2], a[r][3]));
        vst1q_f32(s + r * s_stride, vpaddq_f32(vcvt_f32_f16(vget_low_f16(t)), vcvt_high_f32_f16(t)));
    }
}

// out[row][0..32) += w[row][cell] * v[cell][0..32) for 4 rows and 8 cells at a time
static inline void ggml_fa16_values_4x32(const float16_t * w, int64_t w_stride, const float16_t * v, size_t v_stride, int64_t cells, float16_t * out, int64_t out_stride) {
    float16x8_t a[4][4];
    for (auto & row : a) for (auto & x : row) x = vdupq_n_f16(0);
    for (int64_t c = 0; c < cells; c += 8) {
        const float16x8_t w0 = vld1q_f16(w + c), w1 = vld1q_f16(w + w_stride + c), w2 = vld1q_f16(w + 2 * w_stride + c), w3 = vld1q_f16(w + 3 * w_stride + c);
#define FA16_CELL(j)                                                 \
        for (int i = 0; i < 4; i++) {                                \
            const float16x8_t x = vld1q_f16(v + (c + j) * v_stride + i * 8); \
            a[0][i] = vfmaq_laneq_f16(a[0][i], x, w0, j);            \
            a[1][i] = vfmaq_laneq_f16(a[1][i], x, w1, j);            \
            a[2][i] = vfmaq_laneq_f16(a[2][i], x, w2, j);            \
            a[3][i] = vfmaq_laneq_f16(a[3][i], x, w3, j);            \
        }
        FA16_CELL(0) FA16_CELL(1) FA16_CELL(2) FA16_CELL(3) FA16_CELL(4) FA16_CELL(5) FA16_CELL(6) FA16_CELL(7)
#undef FA16_CELL
    }
    for (int r = 0; r < 4; r++) for (int i = 0; i < 4; i++) vst1q_f16(out + r * out_stride + i * 8, a[r][i]);
}

// e^x for x <= 0
static inline float32x4_t ggml_fa16_exp(float32x4_t x) {
    x = vmaxq_f32(x, vdupq_n_f32(-80.0f));
    const float32x4_t n = vrndnq_f32(vmulq_n_f32(x, 1.44269504f));
    float32x4_t r = vfmsq_n_f32(x, n, 0.693359375f);
    r = vfmaq_n_f32(r, n, 2.12194440e-4f);
    float32x4_t y = vfmaq_n_f32(vdupq_n_f32(4.16664567e-2f), r, 8.33345205e-3f);
    y = vfmaq_f32(vdupq_n_f32(1.66666672e-1f), y, r);
    y = vfmaq_f32(vdupq_n_f32(0.5f), y, r);
    y = vfmaq_f32(vdupq_n_f32(1.0f), y, r);
    y = vfmaq_f32(vdupq_n_f32(1.0f), y, r);
    return vreinterpretq_f32_s32(vaddq_s32(vreinterpretq_s32_f32(y), vshlq_n_s32(vcvtq_s32_f32(n), 23)));
}

// Attention of tokens [t0, t1) for the query heads of key/value head h over cells [c0, c1).
// The weighted values of row r are result[2 * FA16_ROWS + r * dv], not yet divided by the weights' sum; weights are e^(score - base).
static void ggml_fa16_unit(const ggml_tensor * dst, const ggml_fa16_plan & p, int64_t h, int64_t t0, int64_t t1, int64_t c0, int64_t c1, float * result, char * scratch) {
    const ggml_tensor * q = dst->src[0], * k = dst->src[1], * v = dst->src[2], * mask = dst->src[3];
    const int64_t dk = q->ne[0], dv = v->ne[0], heads = p.heads_per_kv, rows = (t1 - t0) * heads;
    const float   scale = ggml_get_op_params_f32(dst, 0);

    float * base = result, * sum = result + FA16_ROWS, * out = result + 2 * FA16_ROWS;
    float *     s  = (float *) scratch;                          // [row][cell]
    float16_t * w  = (float16_t *) (s + FA16_ROWS * FA16_CELLS); // [row][cell]
    float16_t * qs = w + FA16_ROWS * FA16_CELLS;                 // [row][dk]
    float16_t * o  = qs + FA16_ROWS * dk;                        // [row][dv]
    float16_t * kp = o + FA16_ROWS * dv, * vp = kp + FA16_CELLS * dk;

    for (int64_t r = 0; r < rows; r++) {
        base[r] = -INFINITY;
        sum[r]  = 0;
        const float * x = (const float *) ((const char *) q->data + (t0 + r / heads) * q->nb[1] + (h * heads + r % heads) * q->nb[2]);
        for (int64_t i = 0; i < dk; i += 8) {
            // scaled here, so that the sums stay far from f16's limit
            vst1q_f16(qs + r * dk + i, vcvt_high_f16_f32(vcvt_f16_f32(vmulq_n_f32(vld1q_f32(x + i), scale)), vmulq_n_f32(vld1q_f32(x + i + 4), scale)));
        }
    }
    memset(out, 0, rows * dv * sizeof(float));

    const bool pack = rows > 8; // the heads' rows are interleaved in the cache: worth gathering when they're read often
    for (int64_t c = c0; c < c1; c += FA16_CELLS) {
        const int64_t cells = std::min(FA16_CELLS, c1 - c);
        // the mask is the same for all heads
        float mask_min = 0, mask_max = 0;
        if (mask) {
            float16x8_t lo = vdupq_n_f16(INFINITY), hi = vdupq_n_f16(-INFINITY);
            for (int64_t t = t0; t < t1; t++) {
                const float16_t * m = (const float16_t *) ((const char *) mask->data + t * mask->nb[1]) + c;
                int64_t i = 0;
                for (; i + 8 <= cells; i += 8) {
                    lo = vminq_f16(lo, vld1q_f16(m + i));
                    hi = vmaxq_f16(hi, vld1q_f16(m + i));
                }
                for (; i < cells; i++) {
                    lo = vminq_f16(lo, vdupq_n_f16(m[i]));
                    hi = vmaxq_f16(hi, vdupq_n_f16(m[i]));
                }
            }
            mask_min = vminvq_f16(lo);
            mask_max = vmaxvq_f16(hi);
            if (mask_max < -1e4f) {
                continue;
            }
        }

        const float16_t * ks = (const float16_t *) ((const char *) k->data + c * k->nb[1] + h * k->nb[2]);
        const float16_t * vs = (const float16_t *) ((const char *) v->data + c * v->nb[1] + h * v->nb[2]);
        size_t k_stride = k->nb[1] / 2, v_stride = v->nb[1] / 2;
        const int64_t padded = GGML_PAD(cells, 8);
        if (pack || padded != cells) {
            for (int64_t i = 0; i < cells; i++) {
                memcpy(kp + i * dk, ks + i * k_stride, dk * 2);
                memcpy(vp + i * dv, vs + i * v_stride, dv * 2);
            }
            memset(kp + cells * dk, 0, (padded - cells) * dk * 2);
            memset(vp + cells * dv, 0, (padded - cells) * dv * 2);
            ks = kp;
            vs = vp;
            k_stride = dk;
            v_stride = dv;
        }

        for (int64_t r = 0; r < rows; r += 4) {
            for (int64_t i = 0; i < padded; i += 4) {
                ggml_fa16_score_4x4(qs + r * dk, ks + i * k_stride, k_stride, dk, s + r * FA16_CELLS + i, FA16_CELLS);
            }
        }

        float top[FA16_ROWS];
        for (int64_t r = 0; r < rows; r++) {
            float * x = s + r * FA16_CELLS;
            for (int64_t i = cells; i < padded; i++) {
                x[i] = -INFINITY;
            }
            if (mask && (mask_min != 0 || mask_max != 0)) {
                const float16_t * m = (const float16_t *) ((const char *) mask->data + (t0 + r / heads) * mask->nb[1]) + c;
                int64_t i = 0;
                for (; i + 4 <= cells; i += 4) {
                    vst1q_f32(x + i, vaddq_f32(vld1q_f32(x + i), vcvt_f32_f16(vld1_f16(m + i))));
                }
                for (; i < cells; i++) {
                    x[i] += m[i];
                }
            }
            float32x4_t best = vdupq_n_f32(-INFINITY);
            for (int64_t i = 0; i < padded; i += 4) {
                best = vmaxq_f32(best, vld1q_f32(x + i));
            }
            top[r] = vmaxvq_f32(best);
            float16_t * y = w + r * FA16_CELLS;
            if (top[r] < -1e4f) { // nothing here for this token
                memset(y, 0, padded * 2);
                continue;
            }
            const float32x4_t t = vdupq_n_f32(top[r]);
            float32x4_t total = vdupq_n_f32(0);
            for (int64_t i = 0; i < padded; i += 8) {
                const float32x4_t e0 = ggml_fa16_exp(vsubq_f32(vld1q_f32(x + i), t)), e1 = ggml_fa16_exp(vsubq_f32(vld1q_f32(x + i + 4), t));
                total = vaddq_f32(total, vaddq_f32(e0, e1));
                vst1q_f16(y + i, vcvt_high_f16_f32(vcvt_f16_f32(e0), e1));
            }
            // top[r] becomes what this block's weights are multiplied by, and base the largest score so far
            const float higher = std::max(base[r], top[r]);
            const float old    = expf(base[r] - higher);
            const float f      = expf(top[r] - higher);
            if (old != 1.0f) {
                float * d = out + r * dv;
                for (int64_t i = 0; i < dv; i += 4) {
                    vst1q_f32(d + i, vmulq_n_f32(vld1q_f32(d + i), old));
                }
            }
            sum[r]  = sum[r] * old + vaddvq_f32(total) * f;
            base[r] = higher;
            top[r]  = f;
        }

        for (int64_t r = 0; r < rows; r += 4) {
            for (int64_t i = 0; i < dv; i += 32) {
                ggml_fa16_values_4x32(w + r * FA16_CELLS, FA16_CELLS, vs + i, v_stride, padded, o + r * dv + i, dv);
            }
        }
        for (int64_t r = 0; r < rows; r++) {
            if (top[r] < -1e4f) {
                continue;
            }
            float * d = out + r * dv;
            const float16_t * x = o + r * dv;
            for (int64_t i = 0; i < dv; i += 8) {
                const float16x8_t y = vld1q_f16(x + i);
                vst1q_f32(d + i,     vfmaq_n_f32(vld1q_f32(d + i),     vcvt_f32_f16(vget_low_f16(y)), top[r]));
                vst1q_f32(d + i + 4, vfmaq_n_f32(vld1q_f32(d + i + 4), vcvt_high_f32_f16(y), top[r]));
            }
        }
    }
}

// Combines the partial results of a row group and writes them to dst.
static void ggml_fa16_finish(ggml_tensor * dst, const ggml_fa16_plan & p, int64_t h, int64_t t0, int64_t t1, const char * partials) {
    const int64_t dv = dst->src[2]->ne[0];
    for (int64_t r = 0; r < (t1 - t0) * p.heads_per_kv; r++) {
        float * d = (float *) ((char *) dst->data + (t0 + r / p.heads_per_kv) * dst->nb[2] + (h * p.heads_per_kv + r % p.heads_per_kv) * dst->nb[1]);
        float base = -INFINITY, sum = 0;
        for (int64_t i = 0; i < p.splits; i++) {
            base = std::max(base, ((const float *) (partials + i * p.partial_size))[r]);
        }
        float f[256];
        for (int64_t i = 0; i < p.splits; i++) {
            const float * x = (const float *) (partials + i * p.partial_size);
            f[i] = x[FA16_ROWS + r] == 0 ? 0 : expf(x[r] - base);
            sum += x[FA16_ROWS + r] * f[i];
        }
        const float n = sum > 0 ? 1.0f / sum : 0.0f;
        for (int64_t j = 0; j < dv; j += 16) {
            float32x4_t a0 = vdupq_n_f32(0), a1 = a0, a2 = a0, a3 = a0;
            for (int64_t i = 0; i < p.splits; i++) {
                const float * x = (const float *) (partials + i * p.partial_size) + 2 * FA16_ROWS + r * dv + j;
                a0 = vfmaq_n_f32(a0, vld1q_f32(x), f[i]);
                a1 = vfmaq_n_f32(a1, vld1q_f32(x + 4), f[i]);
                a2 = vfmaq_n_f32(a2, vld1q_f32(x + 8), f[i]);
                a3 = vfmaq_n_f32(a3, vld1q_f32(x + 12), f[i]);
            }
            vst1q_f32(d + j, vmulq_n_f32(a0, n));
            vst1q_f32(d + j + 4, vmulq_n_f32(a1, n));
            vst1q_f32(d + j + 8, vmulq_n_f32(a2, n));
            vst1q_f32(d + j + 12, vmulq_n_f32(a3, n));
        }
    }
}

static void ggml_fa16(const ggml_compute_params * params, ggml_tensor * dst) {
    const ggml_fa16_plan p = ggml_fa16_get_plan(dst, params->nth);
    GGML_ASSERT(params->wsize >= p.size(params->nth) && p.splits <= 256);
    char * wdata    = (char *) GGML_PAD((uintptr_t) params->wdata, 64);
    char * scratch  = wdata + params->ith * p.scratch_size;
    char * partials = wdata + params->nth * p.scratch_size;
    const int64_t tokens = dst->src[0]->ne[1], cells = dst->src[1]->ne[1], groups = p.row_groups / dst->src[1]->ne[2];
    const auto range = [&](int64_t group, int64_t & h, int64_t & t0, int64_t & t1) {
        h  = group / groups;
        t0 = group % groups * p.tokens_per_unit;
        t1 = std::min(tokens, t0 + p.tokens_per_unit);
    };
    int64_t h, t0, t1;

    if (params->ith == 0) {
        ggml_threadpool_chunk_set(params->threadpool, 0);
    }
    ggml_barrier(params->threadpool);
    const int64_t units = p.row_groups * p.splits;
    for (int64_t u = ggml_threadpool_chunk_add(params->threadpool, 1); u < units; u = ggml_threadpool_chunk_add(params->threadpool, 1)) {
        range(u / p.splits, h, t0, t1);
        const int64_t c0 = u % p.splits * p.cells_per_split;
        char * result = p.splits > 1 ? partials + u * p.partial_size : scratch + p.scratch_size - 64 - p.partial_size;
        ggml_fa16_unit(dst, p, h, t0, t1, c0, std::min(cells, c0 + p.cells_per_split), (float *) result, scratch);
        if (p.splits == 1) {
            ggml_fa16_finish(dst, p, h, t0, t1, result);
        }
    }
    if (p.splits > 1) {
        ggml_barrier(params->threadpool);
        for (int64_t g = params->ith; g < p.row_groups; g += params->nth) {
            range(g, h, t0, t1);
            ggml_fa16_finish(dst, p, h, t0, t1, partials + g * p.splits * p.partial_size);
        }
    }
}
#endif

// What the graph plan has to reserve for this node with nth threads, 0 when it's not for ggml_fa16.
extern "C" size_t ggml_fa16_work_size(const ggml_tensor * dst, int nth);
size_t ggml_fa16_work_size(const ggml_tensor * dst, int nth) {
#ifdef GGML_FA16
    if (ggml_fa16_supported(dst)) {
        // threads can end up fewer than planned, which splits less
        return ggml_fa16_get_plan(dst, nth).size(nth);
    }
#endif
    GGML_UNUSED(dst);
    GGML_UNUSED(nth);
    return 0;
}
