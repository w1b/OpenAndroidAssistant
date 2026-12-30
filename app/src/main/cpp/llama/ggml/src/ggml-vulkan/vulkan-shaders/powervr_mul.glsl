// Weights packed for PowerVR and activations as u8 (layout: ggml-vulkan-powervr.cpp).
#extension GL_EXT_control_flow_attributes : enable
#extension GL_EXT_shader_16bit_storage : require
#extension GL_EXT_shader_explicit_arithmetic_types_float16 : require

layout(push_constant) uniform parameter {
    uint rows4;       // rows / 4, also the stride of the result
    uint N;
    uint K;
    uint stride;      // of the activations, in vec4
    uint first_row4;  // the binding of the weights starts there
} p;

#ifdef Q6_K
#define RUNS 2 // scales per 32 elements
#define ZERO 32
#else
#define RUNS 1
#define ZERO 8
#endif

// Activations: for every COLS columns and 256 elements, 64 x COLS words of 4 elements, 8 x COLS scales and
// 8 x RUNS x COLS sums.
const uint Y_SCALES = 64 * COLS / 4;
const uint Y_SUMS = Y_SCALES + 8 * COLS / 4;
const uint Y_CHUNK = Y_SUMS + 8 * RUNS * COLS / 4;
