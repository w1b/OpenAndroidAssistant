// Kernels for Arm Mali GPUs: Q4_0 and Q6_K mat-muls, attention and argmax.
//
// Weights are repacked when they are uploaded, in the same number of bytes. Rows are grouped by 64,
// and a smaller matrix is padded to one group. A group stores
// one 32-element block column after the other, each as runs of 64 u32, one per row:
//   Q4_0: 4 runs, the nibbles in their original order but signed
//   Q6_K: 4 runs with the high 4 bits of elements 0-7, 8-15, 16-23, 24-31, then 2 runs with the low 2 bits of 0-15, 16-31
// The scales follow after the last group, again 64 rows at a time:
//   Q4_0: f16 per block column
//   Q6_K: 2 x i8 per block column (4 rows of the first, then of the second), then f16 per 8 block columns
// See vulkan-shaders/mali_mul.glsl.

#include "ggml-vulkan-tuned.h"

#define GGML_COMMON_DECL_CPP
#include "ggml-common.h"

static constexpr int64_t mali_rows = 64;

// Packs block column kb of one row. dst is where that row's data starts in the group's block column.
static void mali_pack_block(const block_q4_0 * src, int64_t kb, uint32_t * dst) {
    uint32_t words[4];
    memcpy(words, src[kb].qs, sizeof(words));
    for (int i = 0; i < 4; i++) {
        dst[i * mali_rows] = words[i] ^ 0x88888888u;
    }
}

static void mali_pack_block(const block_q6_K * src, int64_t kb, uint32_t * dst) {
    const block_q6_K & b = src[kb / 8];
    const int half = kb % 8 / 4, quarter = kb % 4;
    uint32_t low4[8], high2[8];
    memcpy(low4, b.ql + half * 64 + quarter % 2 * 32, 32);
    memcpy(high2, b.qh + half * 32, 32);
    for (int run = 0; run < 2; run++) {
        uint32_t high[2] = {}, low = 0;
        for (int i = 0; i < 4; i++) { // 4 elements at a time
            const uint32_t l = low4[run * 4 + i] >> (quarter / 2 * 4) & 0x0F0F0F0Fu;
            const uint32_t h = high2[run * 4 + i] >> (quarter * 2) & 0x03030303u;
            high[i / 2] |= ((h << 2 | (l >> 2 & 0x03030303u)) ^ 0x08080808u) << (i % 2 * 4); // - 32
            low         |= (l & 0x03030303u) << (i * 2);
        }
        dst[(run * 2)     * mali_rows] = high[0];
        dst[(run * 2 + 1) * mali_rows] = high[1];
        dst[(4 + run)     * mali_rows] = low;
    }
}

// Packs into dst by way of group, because dst is uncached: scattered writes to it would be slow.
template <typename T>
static void mali_pack_group(const T * src, uint8_t * dst, int64_t blocks, int64_t rows, int64_t used_rows, int64_t g, std::vector<uint8_t> & group) {
    constexpr bool    q4         = std::is_same_v<T, block_q4_0>;
    constexpr int64_t runs       = q4 ? 4 : 6;
    const int64_t     src_blocks = q4 ? blocks : blocks / 8;
    const int64_t     n_rows     = std::min(mali_rows, used_rows - g * mali_rows);

    // sizes of the group's elements, i8 scales and f16 scales
    const int64_t q_size = blocks * runs * mali_rows * 4;
    const int64_t s_size = q4 ? 0 : blocks * mali_rows * 2;
    const int64_t d_size = src_blocks * mali_rows * 2;
    const int64_t groups = rows / mali_rows;
    group.assign(q_size + s_size + d_size, 0);
    uint32_t *    q = (uint32_t *) group.data();
    int8_t *      s = (int8_t *) (group.data() + q_size);
    ggml_fp16_t * d = (ggml_fp16_t *) (group.data() + q_size + s_size);

    for (int64_t kb = 0; kb < blocks; kb++) {
        for (int64_t row = 0; row < n_rows; row++) {
            const T * r = src + (g * mali_rows + row) * src_blocks;
            mali_pack_block(r, kb, q + kb * runs * mali_rows + row);
            if constexpr (q4) {
                d[kb * mali_rows + row] = r[kb].d;
            } else {
                s[kb * 128 + row / 4 * 8 + row % 4]     = r[kb / 8].scales[kb % 8 * 2];
                s[kb * 128 + row / 4 * 8 + row % 4 + 4] = r[kb / 8].scales[kb % 8 * 2 + 1];
                if (kb % 8 == 0) {
                    // the shaders' activation scale is for weights that are 16 times too large, these are 4 times
                    d[kb / 8 * mali_rows + row] = ggml_fp32_to_fp16(ggml_fp16_to_fp32(r[kb / 8].d) * 4);
                }
            }
        }
    }
    memcpy(dst + g * q_size, q, q_size);
    memcpy(dst + groups * q_size + g * s_size, s, s_size);
    memcpy(dst + groups * (q_size + s_size) + g * d_size, d, d_size);
}

struct vk_mali_attention_push_constants {
    uint32_t tokens;
    uint32_t first_token;
    uint32_t cells;
    uint32_t chunk;
    uint32_t q_token;
    uint32_t q_head;
    uint32_t k_cell;
    uint32_t k_head;
    uint32_t v_cell;
    uint32_t v_head;
    uint32_t dst_token;
    uint32_t dst_head;
    uint32_t mask_row;
    float    scale;
};

struct vk_mali_push_constants {
    uint32_t M;
    uint32_t N;
    uint32_t K;
    uint32_t stride;
};

struct vk_mali_kernels : vk_tuned_kernels {
    vk_pipeline quantize_pipelines[2];    // one column, four columns
    vk_pipeline mul_vec_pipelines[2][4];  // Q4_0, Q6_K; K split between 1, 2, 4, 8 warps
    vk_pipeline mul_mat_pipelines[2][5];  // Q4_0, Q6_K; K split between 1, 2, 4, 8 warps, or 4 warps with their own columns
    vk_pipeline attend_pipeline, attend_sum_pipeline, argmax_pipeline;

    void describe_pipelines(const describe_fn & describe) override {
        const uint32_t pc = sizeof(vk_mali_push_constants);
        describe(quantize_pipelines[0], "mali_quantize_1", mali_quantize_1_len, mali_quantize_1_data, 2, pc, {16, 1, 1}, {}, 16);
        describe(quantize_pipelines[1], "mali_quantize_4", mali_quantize_4_len, mali_quantize_4_data, 2, pc, {16, 1, 1}, {}, 16);
        const auto describe_mul = [&](int q6, const char * vec_name, size_t vec_len, const char * vec, const char * mat_name, size_t mat_len, const char * mat) {
            for (uint32_t i = 0; i < 4; i++) {
                describe(mul_vec_pipelines[q6][i], vec_name, vec_len, vec, 3, pc, {16, 1, 1}, {1u << i}, 16);
            }
            for (uint32_t i = 0; i < 5; i++) {
                describe(mul_mat_pipelines[q6][i], mat_name, mat_len, mat, 3, pc, {16, 1, 1}, {i < 4 ? 1u << i : 4u, i > 0 && i < 4}, 16);
            }
        };
        describe_mul(0, "mali_mul_vec_q4_0", mali_mul_vec_q4_0_len, mali_mul_vec_q4_0_data, "mali_mul_mat_q4_0", mali_mul_mat_q4_0_len, mali_mul_mat_q4_0_data);
        describe_mul(1, "mali_mul_vec_q6_K", mali_mul_vec_q6_K_len, mali_mul_vec_q6_K_data, "mali_mul_mat_q6_K", mali_mul_mat_q6_K_len, mali_mul_mat_q6_K_data);
        const uint32_t attend_pc = sizeof(vk_mali_attention_push_constants);
        describe(attend_pipeline, "mali_attention", mali_attention_len, mali_attention_data, 5, attend_pc, {1, 1, 1}, {}, 16);
        describe(attend_sum_pipeline, "mali_attention_sum", mali_attention_sum_len, mali_attention_sum_data, 2, attend_pc, {1, 1, 1}, {}, 16);
        describe(argmax_pipeline, "mali_argmax", mali_argmax_len, mali_argmax_data, 2, sizeof(vk_op_push_constants), {1, 1, 1}, {}, 16);
    }

    bool can_pack(const ggml_tensor * t) const override {
        return (t->type == GGML_TYPE_Q4_0 || t->type == GGML_TYPE_Q6_K) && t->view_src == nullptr && t->ne[0] % 256 == 0 &&
               (t->ne[1] % mali_rows == 0 || (t->ne[1] < mali_rows && t->ne[1] % 4 == 0)) && t->ne[2] == 1 && t->ne[3] == 1;
    }

    size_t packed_size(const ggml_tensor * t) const override {
        return GGML_PAD(t->ne[1], mali_rows) * t->nb[1];
    }

    void pack(const ggml_tensor * t, const void * data, void * packed) const override {
        const uint8_t * src = (const uint8_t *) data;
        uint8_t *       dst = (uint8_t *) packed;
        const int64_t rows      = GGML_PAD(t->ne[1], mali_rows);
        const int64_t blocks    = t->ne[0] / 32;
        const int64_t groups    = rows / mali_rows;
        const int64_t n_threads = std::min<int64_t>(4, groups);
        std::vector<std::thread> threads;
        for (int64_t i = 0; i < n_threads; i++) {
            threads.emplace_back([=] {
                std::vector<uint8_t> group;
                for (int64_t g = i * groups / n_threads; g < (i + 1) * groups / n_threads; g++) {
                    if (t->type == GGML_TYPE_Q4_0) {
                        mali_pack_group((const block_q4_0 *) src, dst, blocks, rows, t->ne[1], g, group);
                    } else {
                        mali_pack_group((const block_q6_K *) src, dst, blocks, rows, t->ne[1], g, group);
                    }
                }
            });
        }
        for (auto & th : threads) {
            th.join();
        }
    }

    void mul_mat(ggml_backend_vk_context * ctx, vk_context & subctx, const ggml_tensor * src0, const ggml_tensor * src1, ggml_tensor * dst) override {
        // nothing else can read the repacked weights
        GGML_ASSERT(src1->type == GGML_TYPE_F32 && src1->nb[0] == 4 && src1->nb[1] % 16 == 0 && ggml_is_contiguous(dst) &&
                    src1->nb[2] == src1->nb[1] * src1->ne[1] && src1->nb[3] == src1->nb[2] * src1->ne[2] && dst->src[2] == nullptr);

        const uint32_t M = GGML_PAD(src0->ne[1], mali_rows), K = src0->ne[0], N = ggml_nrows(src1);
        const uint32_t blocks = K / 32;
        const bool     q6     = src0->type == GGML_TYPE_Q6_K;
        const uint32_t cols   = N == 1 ? 1 : 4;
        const uint32_t tiles  = CEIL_DIV(N, cols);

        vk_pipeline quantize = quantize_pipelines[N > 1];
        // Splits K so that enough warps read weights at once: with fewer, latency limits the bandwidth.
        const uint32_t min_warps = N == 1 ? 50 : 200;
        uint32_t split = 0;
        while (split < 3 && ((tiles * M / (uint32_t) mali_rows) << split) < min_warps && blocks >> split > 16) {
            split++;
        }
        const bool share = tiles >= 4 && split == 0;
        vk_pipeline mul = N == 1 ? mul_vec_pipelines[q6][split] : mul_mat_pipelines[q6][share ? 4 : split];
        const std::array<uint32_t, 3> elements = { 16 * (share ? CEIL_DIV(tiles, 4) : tiles), M / (uint32_t) mali_rows, 1 };

        const uint64_t y_size = uint64_t(tiles) * blocks * cols * 36;
        if (ctx->prealloc_size_y < y_size) {
            ctx->prealloc_size_y = y_size;
            ggml_vk_preallocate_buffers(ctx, subctx);
        }
        const vk_subbuffer y { ctx->prealloc_y, 0, y_size };

        // gate and up, or q, k and v, share their activations
        if (ctx->prealloc_y_last_pipeline_used != quantize.get() || ctx->prealloc_y_last_tensor_used != src1 || ctx->prealloc_y_last_k_padded) {
            if (ctx->prealloc_y_need_sync) {
                ggml_vk_sync_buffers(ctx, subctx);
            }
            ggml_pipeline_request_descriptor_sets(ctx, quantize, 1);
            ggml_vk_dispatch_pipeline(ctx, subctx, quantize, { ggml_vk_tensor_subbuffer(ctx, src1), y },
                                      vk_mali_push_constants { M, N, K, (uint32_t) (src1->nb[1] / 16) }, { tiles * blocks, 1, 1 });
            ggml_vk_sync_buffers(ctx, subctx);
            ctx->prealloc_y_last_pipeline_used = quantize.get();
            ctx->prealloc_y_last_tensor_used   = src1;
            ctx->prealloc_y_last_k_padded      = false;
        }

        ggml_pipeline_request_descriptor_sets(ctx, mul, 1);
        vk_subbuffer weights = ggml_vk_tensor_subbuffer(ctx, src0);
        weights.size = packed_size(src0);
        ggml_vk_dispatch_pipeline(ctx, subctx, mul, { weights, y, ggml_vk_tensor_subbuffer(ctx, dst) },
                                  vk_mali_push_constants { M, N, K, (uint32_t) src0->ne[1] / 4 }, elements);
        ctx->prealloc_y_need_sync = true;
    }

    bool can_attend(const ggml_backend_vk_context * ctx, const ggml_tensor * dst) const override {
        const ggml_tensor * q = dst->src[0], * k = dst->src[1], * v = dst->src[2], * mask = dst->src[3];
        const auto strides_ok = [&](const ggml_tensor * t) {
            return t->nb[0] == ggml_type_size(t->type) && t->nb[1] % 16 == 0 && t->nb[2] % 16 == 0 && t->ne[3] == 1 &&
                   get_misalign_bytes(ctx, t) == 0;
        };
        return mask != nullptr && dst->src[4] == nullptr && dst->src[5] == nullptr && dst->src[6] == nullptr &&
               q->type == GGML_TYPE_F32 && k->type == GGML_TYPE_F16 && v->type == GGML_TYPE_F16 && mask->type == GGML_TYPE_F16 &&
               q->ne[0] == 128 && v->ne[0] == 128 && q->ne[2] == 16 && k->ne[2] == 4 && v->ne[2] == 4 &&
               mask->ne[1] >= q->ne[1] && mask->ne[2] == 1 && mask->ne[3] == 1 && ggml_is_contiguous(mask) &&
               get_misalign_bytes(ctx, mask) == 0 && strides_ok(q) && strides_ok(k) && strides_ok(v) && strides_ok(dst) &&
               ggml_get_op_params_f32(dst, 1) == 0.0f && ggml_get_op_params_f32(dst, 2) == 0.0f;
    }

    void attend(ggml_backend_vk_context * ctx, vk_context & subctx, ggml_tensor * dst) override {
        const ggml_tensor * q = dst->src[0], * k = dst->src[1], * v = dst->src[2], * mask = dst->src[3];
        const uint32_t n     = q->ne[1];
        const uint32_t cells = k->ne[1];
        // A partial result takes 2 KB for every token, key/value head and chunk, so long batches go in turns.
        const uint32_t max_tokens = 64;

        // Few tokens need many chunks to keep the GPU busy.
        const auto chunk_for = [&](uint32_t tokens) {
            const uint32_t chunks = std::max(CEIL_DIV(cells, 512u), CEIL_DIV(64u, tokens));
            return std::max(32u, CEIL_DIV(cells, chunks));
        };
        const auto partial_size = [&](uint32_t tokens) {
            return uint64_t(CEIL_DIV(cells, chunk_for(tokens))) * tokens * 4 * (2 + 4 * 32) * 16;
        };
        const uint64_t size = std::max(partial_size(std::min(n, max_tokens)), n > max_tokens && n % max_tokens ? partial_size(n % max_tokens) : 0);
        if (ctx->prealloc_size_split_k < size) {
            ctx->prealloc_size_split_k = size;
            ggml_vk_preallocate_buffers(ctx, subctx);
        }
        const vk_subbuffer partial { ctx->prealloc_split_k, 0, size };

        for (uint32_t first = 0; first < n; first += max_tokens) {
            const uint32_t tokens = std::min(n - first, max_tokens);
            const vk_mali_attention_push_constants pc = {
                tokens, first, cells, chunk_for(tokens),
                (uint32_t) q->nb[1] / 16, (uint32_t) q->nb[2] / 16, (uint32_t) k->nb[1] / 16, (uint32_t) k->nb[2] / 16,
                (uint32_t) v->nb[1] / 16, (uint32_t) v->nb[2] / 16, (uint32_t) dst->nb[2] / 16, (uint32_t) dst->nb[1] / 16,
                (uint32_t) mask->ne[0], ggml_get_op_params_f32(dst, 0),
            };
            if (ctx->prealloc_split_k_need_sync) {
                ggml_vk_sync_buffers(ctx, subctx);
            }
            ggml_pipeline_request_descriptor_sets(ctx, attend_pipeline, 1);
            ggml_pipeline_request_descriptor_sets(ctx, attend_sum_pipeline, 1);
            ggml_vk_dispatch_pipeline(ctx, subctx, attend_pipeline,
                { ggml_vk_tensor_subbuffer(ctx, q), ggml_vk_tensor_subbuffer(ctx, k), ggml_vk_tensor_subbuffer(ctx, v),
                  ggml_vk_tensor_subbuffer(ctx, mask), partial }, pc, { tokens * 4, CEIL_DIV(cells, pc.chunk), 1 });
            ggml_vk_sync_buffers(ctx, subctx);
            ggml_vk_dispatch_pipeline(ctx, subctx, attend_sum_pipeline,
                { partial, ggml_vk_tensor_subbuffer(ctx, dst) }, pc, { tokens * 4, 1, 1 });
            ctx->prealloc_split_k_need_sync = true;
        }
    }

    vk_pipeline argmax(const ggml_tensor * src) const override {
        return src->ne[0] % 4 == 0 && src->ne[0] >= 1024 && ggml_nrows(src) <= 512 ? argmax_pipeline : nullptr;
    }
};

std::shared_ptr<vk_tuned_kernels> ggml_vk_mali_kernels(const vk_device & device) {
    const bool fits = device->vendor_id == VK_VENDOR_ID_ARM && device->integer_dot_product && device->fp16 &&
                      device->subgroup_size == 16 && device->subgroup_size_control;
    return fits ? std::make_shared<vk_mali_kernels>() : nullptr;
}
