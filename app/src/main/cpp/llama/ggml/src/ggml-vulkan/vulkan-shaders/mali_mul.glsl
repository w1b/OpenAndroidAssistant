// Weights repacked for Mali (ggml-vulkan-mali.h): 64 rows are interleaved, so the 16 invocations of a warp load
// neighbouring vec4s, 4 rows each. Mali has no local memory: shared arrays are ordinary cached memory, so nothing
// is staged through them.
#extension GL_EXT_control_flow_attributes : enable
#extension GL_EXT_shader_16bit_storage : require
#extension GL_EXT_shader_explicit_arithmetic_types_float16 : require
#extension GL_EXT_shader_explicit_arithmetic_types_int8 : require
#extension GL_EXT_integer_dot_product : require

layout(constant_id = 0) const uint WARPS = 1;
layout(local_size_x = 16, local_size_y_id = 0, local_size_z = 1) in;

layout(binding = 0) readonly buffer A { uvec4 a[]; };
layout(binding = 0) readonly buffer AD { f16vec4 a_d[]; };
#ifdef Q6_K
layout(binding = 0) readonly buffer AS { uvec2 a_scale[]; };
#endif
layout(binding = 1) readonly buffer B { ivec4 b[]; };
layout(binding = 2) writeonly buffer D { vec4 d[]; };

layout(push_constant) uniform parameter {
    uint M;
    uint N;
    uint K;
    uint stride; // of d, in vec4
} p;

ivec4 dot4(uvec4 v, int y) {
    return ivec4(dotPacked4x8EXT(int(v.x), y), dotPacked4x8EXT(int(v.y), y),
                 dotPacked4x8EXT(int(v.z), y), dotPacked4x8EXT(int(v.w), y));
}

// A block column (32 elements) has RUNS scales, each for STEPS steps of 4 elements. WORD() is where a step's
// activations are and ELEMENTS() its weights as int8: 16 * q for Q4_0, 4 * q for Q6_K.
#ifdef Q6_K
#define RUNS 2
#define STEPS 4
#define COLUMN 96
#define WORD(run, i) ((i) * 2 + (run))
#define LOAD_RUN(col, run) \
    const uvec4 q0 = a[(col) * COLUMN + (run) * 32 + lane]; \
    const uvec4 q1 = a[(col) * COLUMN + (run) * 32 + 16 + lane]; \
    const uvec4 low = a[(col) * COLUMN + 64 + (run) * 16 + lane];
#define ELEMENTS(i) \
    (((((i) < 2 ? q0 : q1) << (((i) & 1) == 0 ? 4 : 0)) & 0xF0F0F0F0u) | \
     (((i) == 0 ? low << 2 : low >> (2 * (i) - 2)) & 0x0C0C0C0Cu))

vec4 weight_scale(uint a0, uint kb, uint run, uint lane) {
    const uint blocks = p.M * p.K / 32;
    const int s = int(a_scale[blocks * 3 + (a0 + kb) * 16 + lane][run]);
    const vec4 d = vec4(a_d[blocks * 13 / 4 + (a0 + kb) / 8 * 16 + lane]);
    return vec4(s << 24 >> 24, s << 16 >> 24, s << 8 >> 24, s >> 24) * d;
}
#else
#define RUNS 1
#define STEPS 8
#define COLUMN 64
#define WORD(run, i) (i)
#define LOAD_RUN(col, run) \
    const uvec4 q[4] = { a[(col) * COLUMN + lane], a[(col) * COLUMN + 16 + lane], \
                         a[(col) * COLUMN + 32 + lane], a[(col) * COLUMN + 48 + lane] };
#define ELEMENTS(i) ((q[(i) >> 1] << (((i) & 1) == 0 ? 4 : 0)) & 0xF0F0F0F0u)

vec4 weight_scale(uint a0, uint kb, uint run, uint lane) {
    return vec4(a_d[p.M * p.K / 16 + (a0 + kb) * 16 + lane]);
}
#endif
