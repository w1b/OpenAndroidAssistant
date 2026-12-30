#pragma once

// Kernels written for one family of GPUs, used instead of the generic ones where they apply. A family is one source
// file with its own shaders. ggml-vulkan-tuned.cpp picks the family for a device, and is the one place that knows what
// else a device needs. To support another GPU, add a file like ggml-vulkan-mali.cpp and a line there.

#include "ggml-vulkan-common.h"

#include <functional>

struct vk_tuned_kernels {
    virtual ~vk_tuned_kernels() = default;

    // Describes a pipeline, which is compiled when it's first used. Shaders run with full subgroups of the given size.
    using describe_fn = std::function<void(vk_pipeline & pipeline, const char * name, size_t len, const char * data, uint32_t bindings,
                                           uint32_t push_constants_size, std::array<uint32_t, 3> wg_denoms,
                                           const std::vector<uint32_t> & spec_constants, uint32_t subgroup_size)>;
    virtual void describe_pipelines(const describe_fn & describe) = 0;

    // Weights are stored in the family's own layout. Nothing else can read them, so mul_mat has to take every use of a
    // tensor that can be packed.
    virtual bool   can_pack(const ggml_tensor * t) const = 0;
    virtual size_t packed_size(const ggml_tensor * t) const = 0;
    virtual void   pack(const ggml_tensor * t, const void * src, void * dst) const = 0;
    virtual void   mul_mat(ggml_backend_vk_context * ctx, vk_context & subctx, const ggml_tensor * src0, const ggml_tensor * src1, ggml_tensor * dst) = 0;

    // GGML_OP_FLASH_ATTN_EXT
    virtual bool can_attend(const ggml_backend_vk_context * ctx, const ggml_tensor * dst) const = 0;
    virtual void attend(ggml_backend_vk_context * ctx, vk_context & subctx, ggml_tensor * dst) = 0;

    // GGML_OP_ARGMAX with the generic push constants, or null for the generic pipeline
    virtual vk_pipeline argmax(const ggml_tensor * src) const = 0;
};

// Changes what the backend does on devices where its defaults are slow or the driver gets them wrong. Called when the
// device's properties are known, before anything is created on it.
void ggml_vk_adapt_to_device(vk_device & device);

// The kernels for this device, or null.
std::shared_ptr<vk_tuned_kernels> ggml_vk_tuned_for(const vk_device & device);

// Whether t is a weight stored in the layout of device->tuned.
bool ggml_vk_is_packed(const vk_device & device, const ggml_tensor * t);

// One per family; null if the device isn't one of them.
std::shared_ptr<vk_tuned_kernels> ggml_vk_mali_kernels(const vk_device & device);
std::shared_ptr<vk_tuned_kernels> ggml_vk_powervr_kernels(const vk_device & device);
