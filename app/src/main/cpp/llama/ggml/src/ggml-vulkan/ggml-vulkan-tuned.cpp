#include "ggml-vulkan-tuned.h"

void ggml_vk_adapt_to_device(vk_device & device) {
    if (device->vendor_id == VK_VENDOR_ID_ARM) {
        device->coopmat_support = false; // several times slower than the integer dot product paths on Mali-G715
    }
    if (device->driver_id == vk::DriverId::eImaginationProprietary) {
        // Ten times slower than plain shaders on the DXT-48-1536, and the driver (26.1@6967606) fails to compile some
        // of the attention shaders and crashes on optimized SPIR-V with cooperative matrices.
        device->coopmat_support = false;
    }
}

std::shared_ptr<vk_tuned_kernels> ggml_vk_tuned_for(const vk_device & device) {
    if (getenv("GGML_VK_DISABLE_TUNED") != nullptr) {
        return nullptr;
    }
    for (const auto family : { ggml_vk_mali_kernels, ggml_vk_powervr_kernels }) {
        if (auto kernels = family(device)) {
            return kernels;
        }
    }
    return nullptr;
}

bool ggml_vk_is_packed(const vk_device & device, const ggml_tensor * t) {
    return device->tuned && t->buffer != nullptr && ggml_backend_buffer_get_usage(t->buffer) == GGML_BACKEND_BUFFER_USAGE_WEIGHTS &&
           device->tuned->can_pack(t);
}
