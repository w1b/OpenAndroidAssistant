// Kernels for Imagination PowerVR GPUs, tuned on the D-Series DXT-48-1536: Q4_0 and Q6_K mat-muls, and attention.
//
// What decides their shape, measured in G/s at 1.1 GHz: dot products of 4 u8 200 (4 times slower for i8), of 4 f16 330,
// f32 multiply-adds 770, but other integer operations 200, conversions between integers and floats 100, load
// instructions 25 (of up to 16 bytes), and a subgroupAdd costs as much as 90 multiply-adds.
//
// Weights are packed when they are uploaded. Rows are in groups of 64, padded at the end, and each group is contiguous,
// so that a matrix larger than maxStorageBufferRange (128 MB) can be bound in parts. A group stores one chunk of 256
// elements after the other. An invocation computes 4 rows, and its data for 32 elements is contiguous, because loads are
// fastest in runs of 64 bytes. A chunk has 8 such blocks, each with
//   Q4_0: 16 x 4 uvec4, a u32 for each of the 4 rows with elements 0-3 in the low nibbles and 4-7 in the high ones,
//         then 16 x 4 f16 scales
//   Q6_K: 16 x 6 uvec4, 4 like that with the high 4 bits and 2 with the low 2 bits of elements 0-15 and 16-31,
//         then 2 x 16 x 4 f16 scales, for elements 0-15 and 16-31
// See vulkan-shaders/powervr_mul_mat.comp.

#include "ggml-vulkan-tuned.h"

#define GGML_COMMON_DECL_CPP
#include "ggml-common.h"

static constexpr int64_t powervr_rows = 64;

// Bytes of 256 elements of one row.
static size_t powervr_chunk_size(ggml_type type) {
    return type == GGML_TYPE_Q4_0 ? 8 * (16 + 2) : 8 * (24 + 4);
}

static void powervr_pack_group(const block_q4_0 * src, int64_t blocks, int64_t rows, uint8_t * dst) {
    constexpr uint32_t low = 0x0F0F0F0Fu;
    for (int64_t kb = 0; kb < blocks; kb++) {
        uint32_t *    words  = (uint32_t *) dst;
        ggml_fp16_t * scales = (ggml_fp16_t *) (words + 4 * powervr_rows);
        for (int64_t r = 0; r < rows; r++) {
            const block_q4_0 & b = src[r * blocks + kb];
            uint32_t q[4];
            memcpy(q, b.qs, sizeof(q));
            uint32_t * w = words + r / 4 * 16 + r % 4;
            w[0]  = (q[0] & low) | (q[1] & low) << 4;
            w[4]  = (q[2] & low) | (q[3] & low) << 4;
            w[8]  = (q[0] >> 4 & low) | (q[1] & ~low);
            w[12] = (q[2] >> 4 & low) | (q[3] & ~low);
            scales[r] = b.d;
        }
        dst += (16 + 2) * powervr_rows;
    }
}

static void powervr_pack_group(const block_q6_K * src, int64_t blocks, int64_t rows, uint8_t * dst) {
    for (int64_t kb = 0; kb < blocks; kb++) {
        uint32_t *    words  = (uint32_t *) dst;
        ggml_fp16_t * scales = (ggml_fp16_t *) (words + 6 * powervr_rows);
        const int half = kb % 8 / 4, quarter = kb % 4;
        for (int64_t r = 0; r < rows; r++) {
            const block_q6_K & b = src[r * (blocks / 8) + kb / 8];
            uint32_t low4[8], high2[8];
            memcpy(low4, b.ql + half * 64 + quarter % 2 * 32, 32);
            memcpy(high2, b.qh + half * 32, 32);
            uint32_t * w = words + r / 4 * 24 + r % 4;
            for (int run = 0; run < 2; run++) {
                uint32_t low = 0;
                for (int i = 0; i < 4; i++) { // 4 elements at a time
                    const uint32_t l = low4[run * 4 + i] >> (quarter / 2 * 4) & 0x0F0F0F0Fu;
                    const uint32_t h = high2[run * 4 + i] >> (quarter * 2) & 0x03030303u;
                    const uint32_t v = h << 2 | (l >> 2 & 0x03030303u);
                    uint32_t & high = w[(run * 2 + i / 2) * 4];
                    high = i % 2 == 0 ? v : high | v << 4;
                    low |= (l & 0x03030303u) << (i * 2);
                }
                w[(4 + run) * 4] = low;
                const float scale = ggml_fp16_to_fp32(b.d) * b.scales[kb % 8 * 2 + run];
                scales[run * powervr_rows + r] = ggml_fp32_to_fp16(scale);
            }
        }
        dst += (24 + 4) * powervr_rows;
    }
}

struct vk_powervr_push_constants {
    uint32_t rows4;
    uint32_t N;
    uint32_t K;
    uint32_t stride;
    uint32_t first_row4;
};

struct vk_powervr_attention_push_constants {
    uint32_t tokens;
    uint32_t first_token;
    uint32_t cells;
    uint32_t chunks;
    uint32_t parts;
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

struct vk_powervr_kernels : vk_tuned_kernels {
    static constexpr uint32_t max_split = 6;            // log2, + 1
    vk_pipeline quantize_pipelines[2][3];               // Q4_0, Q6_K; 1, 2 or 4 columns
    vk_pipeline mul_mat_pipelines[2][3][max_split];     // and K split between 1, 2, 4, .. 32 invocations
    vk_pipeline attend_weights_pipeline, attend_values_pipeline, attend_sum_pipeline;

    void describe_pipelines(const describe_fn & describe) override {
        const uint32_t pc = sizeof(vk_powervr_push_constants);
        const auto describe_mul = [&](int q6, int log2_cols, const char * quantize_name, size_t quantize_len, const char * quantize, const char * name, size_t len, const char * data) {
            describe(quantize_pipelines[q6][log2_cols], quantize_name, quantize_len, quantize, 2, pc, {1, 1, 1}, {}, 64);
            for (uint32_t i = 0; i < max_split; i++) {
                describe(mul_mat_pipelines[q6][log2_cols][i], name, len, data, 3, pc, {1, 1, 1}, {1u << i}, 128);
            }
        };
        describe_mul(0, 0, "powervr_quantize_q4_0_1", powervr_quantize_q4_0_1_len, powervr_quantize_q4_0_1_data, "powervr_mul_mat_q4_0_1", powervr_mul_mat_q4_0_1_len, powervr_mul_mat_q4_0_1_data);
        describe_mul(0, 1, "powervr_quantize_q4_0_2", powervr_quantize_q4_0_2_len, powervr_quantize_q4_0_2_data, "powervr_mul_mat_q4_0_2", powervr_mul_mat_q4_0_2_len, powervr_mul_mat_q4_0_2_data);
        describe_mul(0, 2, "powervr_quantize_q4_0_4", powervr_quantize_q4_0_4_len, powervr_quantize_q4_0_4_data, "powervr_mul_mat_q4_0_4", powervr_mul_mat_q4_0_4_len, powervr_mul_mat_q4_0_4_data);
        describe_mul(1, 0, "powervr_quantize_q6_K_1", powervr_quantize_q6_K_1_len, powervr_quantize_q6_K_1_data, "powervr_mul_mat_q6_K_1", powervr_mul_mat_q6_K_1_len, powervr_mul_mat_q6_K_1_data);
        describe_mul(1, 1, "powervr_quantize_q6_K_2", powervr_quantize_q6_K_2_len, powervr_quantize_q6_K_2_data, "powervr_mul_mat_q6_K_2", powervr_mul_mat_q6_K_2_len, powervr_mul_mat_q6_K_2_data);
        describe_mul(1, 2, "powervr_quantize_q6_K_4", powervr_quantize_q6_K_4_len, powervr_quantize_q6_K_4_data, "powervr_mul_mat_q6_K_4", powervr_mul_mat_q6_K_4_len, powervr_mul_mat_q6_K_4_data);
        const uint32_t attend_pc = sizeof(vk_powervr_attention_push_constants);
        describe(attend_weights_pipeline, "powervr_attention_weights", powervr_attention_weights_len, powervr_attention_weights_data, 5, attend_pc, {1, 1, 1}, {}, 128);
        describe(attend_values_pipeline, "powervr_attention_values", powervr_attention_values_len, powervr_attention_values_data, 4, attend_pc, {1, 1, 1}, {}, 64);
        describe(attend_sum_pipeline, "powervr_attention_sum", powervr_attention_sum_len, powervr_attention_sum_data, 2, attend_pc, {1, 1, 1}, {}, 128);
    }

    bool can_pack(const ggml_tensor * t) const override {
        return (t->type == GGML_TYPE_Q4_0 || t->type == GGML_TYPE_Q6_K) && t->view_src == nullptr && t->ne[0] % 256 == 0 &&
               t->ne[1] % 4 == 0 && t->ne[2] == 1 && t->ne[3] == 1;
    }

    static size_t group_size(const ggml_tensor * t) {
        return powervr_rows * (t->ne[0] / 256) * powervr_chunk_size(t->type);
    }

    size_t packed_size(const ggml_tensor * t) const override {
        return CEIL_DIV(t->ne[1], powervr_rows) * group_size(t);
    }

    void pack(const ggml_tensor * t, const void * data, void * packed) const override {
        const int64_t groups    = CEIL_DIV(t->ne[1], powervr_rows);
        const size_t  size      = group_size(t);
        const int64_t n_threads = std::min<int64_t>(6, groups);
        std::atomic<int64_t> next { 0 };
        std::vector<std::thread> threads;
        for (int64_t i = 0; i < n_threads; i++) {
            threads.emplace_back([&] {
                std::vector<uint8_t> group; // packed may be uncached, scattered writes to it would be slow
                for (int64_t g; (g = next++) < groups;) {
                    group.assign(size, 0);
                    const uint8_t * src  = (const uint8_t *) data + g * powervr_rows * t->nb[1];
                    const int64_t   rows = std::min(powervr_rows, t->ne[1] - g * powervr_rows);
                    if (t->type == GGML_TYPE_Q4_0) {
                        powervr_pack_group((const block_q4_0 *) src, t->ne[0] / 32, rows, group.data());
                    } else {
                        powervr_pack_group((const block_q6_K *) src, t->ne[0] / 32, rows, group.data());
                    }
                    memcpy((uint8_t *) packed + g * size, group.data(), size);
                }
            });
        }
        for (auto & th : threads) {
            th.join();
        }
    }

    void mul_mat(ggml_backend_vk_context * ctx, vk_context & subctx, const ggml_tensor * src0, const ggml_tensor * src1, ggml_tensor * dst) override {
        GGML_ASSERT(src1->type == GGML_TYPE_F32 && src1->nb[0] == 4 && src1->nb[1] % 16 == 0 && ggml_is_contiguous(dst) &&
                    src1->nb[2] == src1->nb[1] * src1->ne[1] && src1->nb[3] == src1->nb[2] * src1->ne[2] && dst->src[2] == nullptr);

        const uint32_t M      = src0->ne[1], N = ggml_nrows(src1), K = src0->ne[0];
        const bool     q6     = src0->type == GGML_TYPE_Q6_K;
        const uint32_t log2_cols = N == 1 ? 0 : N == 2 ? 1 : 2;
        const uint32_t cols   = 1u << log2_cols;
        const uint32_t tiles  = CEIL_DIV(N, cols);
        const uint32_t rows4  = GGML_PAD(M, powervr_rows) / 4;

        // see powervr_mul.glsl
        const uint64_t y_tile = uint64_t(K / 256) * (64 + 8 + 8 * (q6 ? 2 : 1)) * cols * 4;
        if (ctx->prealloc_size_y < y_tile * tiles) {
            ctx->prealloc_size_y = y_tile * tiles;
            ggml_vk_preallocate_buffers(ctx, subctx);
        }
        const vk_subbuffer y { ctx->prealloc_y, 0, y_tile * tiles };

        // gate and up, or q, k and v, share their activations
        vk_pipeline quantize = quantize_pipelines[q6][log2_cols];
        if (ctx->prealloc_y_last_pipeline_used != quantize.get() || ctx->prealloc_y_last_tensor_used != src1 || ctx->prealloc_y_last_k_padded) {
            if (ctx->prealloc_y_need_sync) {
                ggml_vk_sync_buffers(ctx, subctx);
            }
            ggml_pipeline_request_descriptor_sets(ctx, quantize, 1);
            ggml_vk_dispatch_pipeline(ctx, subctx, quantize, { ggml_vk_tensor_subbuffer(ctx, src1), y },
                                      vk_powervr_push_constants { M / 4, N, K, (uint32_t) (src1->nb[1] / 16), 0 }, { tiles * (K / 256), 1, 1 });
            ggml_vk_sync_buffers(ctx, subctx);
            ctx->prealloc_y_last_pipeline_used = quantize.get();
            ctx->prealloc_y_last_tensor_used   = src1;
            ctx->prealloc_y_last_k_padded      = false;
        }

        // The GPU needs many invocations at a time, and short ones: it runs empty while the last ones of a dispatch finish.
        // Measured with 7680 x 2048 weights: 96 subgroups are 10% faster than no split for 1 and 8 columns, 200 are slower.
        constexpr uint32_t min_subgroups = 96;
        constexpr uint32_t min_blocks    = 4;
        uint32_t split = 0;
        while (split + 1 < max_split && (tiles * rows4 / 128) << split < min_subgroups && (K / 32) >> (split + 1) >= min_blocks) {
            split++;
        }
        vk_pipeline mul = mul_mat_pipelines[q6][log2_cols][split];
        const uint32_t width = 128 >> split; // rows / 4 per workgroup

        // in parts, where the weights or the result are larger than a binding can be
        const uint32_t range     = ctx->device->properties.limits.maxStorageBufferRange;
        const uint32_t max_rows4 = range / group_size(src0) / 8 * 128; // whole workgroups
        const uint32_t max_tiles = range / (cols * dst->nb[1]);
        for (uint32_t tile = 0; tile < tiles; tile += max_tiles) {
            const uint32_t n_tiles = std::min(tiles - tile, max_tiles);
            for (uint32_t row4 = 0; row4 < rows4; row4 += max_rows4) {
                const uint32_t n_rows4 = std::min(rows4 - row4, max_rows4);
                vk_subbuffer weights = ggml_vk_tensor_subbuffer(ctx, src0);
                weights.offset += row4 / 16 * group_size(src0);
                weights.size    = n_rows4 / 16 * group_size(src0);
                vk_subbuffer result = ggml_vk_tensor_subbuffer(ctx, dst);
                result.offset += uint64_t(tile) * cols * dst->nb[1];
                result.size    = std::min(N - tile * cols, n_tiles * cols) * dst->nb[1];
                ggml_pipeline_request_descriptor_sets(ctx, mul, 1);
                ggml_vk_dispatch_pipeline(ctx, subctx, mul, { weights, vk_subbuffer { y.buffer, tile * y_tile, n_tiles * y_tile }, result },
                                          vk_powervr_push_constants { M / 4, N - tile * cols, K, 0, row4 }, { n_tiles, CEIL_DIV(n_rows4, width), 1 });
            }
        }
        ctx->prealloc_y_need_sync = true;
    }

    bool can_attend(const ggml_backend_vk_context * ctx, const ggml_tensor * dst) const override {
        const ggml_tensor * q = dst->src[0], * k = dst->src[1], * v = dst->src[2], * mask = dst->src[3];
        const auto strides_ok = [&](const ggml_tensor * t, size_t unit) {
            return t->nb[0] == ggml_type_size(t->type) && t->nb[1] % unit == 0 && t->nb[2] % unit == 0 && t->ne[3] == 1 &&
                   get_misalign_bytes(ctx, t) == 0;
        };
        return mask != nullptr && dst->src[4] == nullptr && dst->src[5] == nullptr && dst->src[6] == nullptr &&
               q->type == GGML_TYPE_F32 && k->type == GGML_TYPE_F16 && v->type == GGML_TYPE_F16 && mask->type == GGML_TYPE_F16 &&
               q->ne[0] == 128 && v->ne[0] == 128 && q->ne[2] == 16 && k->ne[2] == 4 && v->ne[2] == 4 &&
               mask->ne[1] >= q->ne[1] && mask->ne[2] == 1 && mask->ne[3] == 1 && ggml_is_contiguous(mask) &&
               get_misalign_bytes(ctx, mask) == 0 && strides_ok(q, 16) && strides_ok(k, 16) && strides_ok(v, 16) && strides_ok(dst, 16) &&
               k->ne[1] % 8 == 0 && mask->ne[0] % 4 == 0 &&
               ggml_get_op_params_f32(dst, 1) == 0.0f && ggml_get_op_params_f32(dst, 2) == 0.0f;
    }

    void attend(ggml_backend_vk_context * ctx, vk_context & subctx, ggml_tensor * dst) override {
        const ggml_tensor * q = dst->src[0], * k = dst->src[1], * v = dst->src[2], * mask = dst->src[3];
        const uint32_t n      = q->ne[1];
        const uint32_t cells  = k->ne[1];
        const uint32_t chunks = CEIL_DIV(cells, 1024u);
        // The weights take 8 KB for every token, key/value head and chunk, so long batches go in turns.
        const uint32_t max_tokens = std::min(n, 64u);
        // Few tokens are split into parts, so that enough workgroups read values at once.
        const uint32_t parts = std::max(1u, std::min(cells / 64, 32 / max_tokens));

        const uint64_t w_size    = uint64_t(max_tokens) * 4 * chunks * 1024 * 8;
        const uint64_t s_size    = uint64_t(max_tokens) * 4 * chunks * 32;
        const uint64_t part_size = parts > 1 ? uint64_t(parts) * max_tokens * 512 * 16 : 16;
        if (ctx->prealloc_size_split_k < w_size + s_size + part_size) {
            ctx->prealloc_size_split_k = w_size + s_size + part_size;
            ggml_vk_preallocate_buffers(ctx, subctx);
        }
        const vk_subbuffer weights { ctx->prealloc_split_k, 0, w_size };
        const vk_subbuffer stats { ctx->prealloc_split_k, w_size, s_size };
        const vk_subbuffer part { ctx->prealloc_split_k, w_size + s_size, part_size };

        for (uint32_t first = 0; first < n; first += max_tokens) {
            const uint32_t tokens = std::min(n - first, max_tokens);
            const vk_powervr_attention_push_constants pc = {
                tokens, first, cells, chunks, parts,
                (uint32_t) q->nb[1] / 16, (uint32_t) q->nb[2] / 16, (uint32_t) k->nb[1] / 16, (uint32_t) k->nb[2] / 16,
                (uint32_t) v->nb[1] / 16, (uint32_t) v->nb[2] / 16, (uint32_t) dst->nb[2] / 16, (uint32_t) dst->nb[1] / 16,
                (uint32_t) mask->ne[0], ggml_get_op_params_f32(dst, 0),
            };
            if (ctx->prealloc_split_k_need_sync) {
                ggml_vk_sync_buffers(ctx, subctx);
            }
            ggml_pipeline_request_descriptor_sets(ctx, attend_weights_pipeline, 1);
            ggml_vk_dispatch_pipeline(ctx, subctx, attend_weights_pipeline,
                { ggml_vk_tensor_subbuffer(ctx, q), ggml_vk_tensor_subbuffer(ctx, k), ggml_vk_tensor_subbuffer(ctx, mask), weights, stats }, pc, { tokens * 4, chunks, 1 });
            ggml_vk_sync_buffers(ctx, subctx);
            const vk_subbuffer result = ggml_vk_tensor_subbuffer(ctx, dst);
            ggml_pipeline_request_descriptor_sets(ctx, attend_values_pipeline, 1);
            ggml_vk_dispatch_pipeline(ctx, subctx, attend_values_pipeline,
                { ggml_vk_tensor_subbuffer(ctx, v), weights, stats, parts > 1 ? part : result }, pc, { tokens, parts, 1 });
            if (parts > 1) {
                ggml_vk_sync_buffers(ctx, subctx);
                ggml_pipeline_request_descriptor_sets(ctx, attend_sum_pipeline, 1);
                ggml_vk_dispatch_pipeline(ctx, subctx, attend_sum_pipeline, { part, result }, pc, { tokens, 4, 1 });
            }
            ctx->prealloc_split_k_need_sync = true;
        }
    }

    vk_pipeline argmax(const ggml_tensor *) const override {
        return nullptr;
    }
};

std::shared_ptr<vk_tuned_kernels> ggml_vk_powervr_kernels(const vk_device & device) {
    const bool fits = device->vendor_id == VK_VENDOR_ID_IMAGINATION && device->fp16 && device->integer_dot_unsigned && device->subgroup_size_control &&
                      device->subgroup_min_size <= 32 && device->subgroup_max_size >= 128;
    return fits ? std::make_shared<vk_powervr_kernels>() : nullptr;
}
