// Attention for PowerVR in passes (ggml-vulkan-powervr.cpp): f16 keys and values of 128 elements, 4 key/value heads with
// 4 query heads each. Invocations take different cells instead of parts of a vector, so that a score needs no subgroup
// operation, which is slow here.
#extension GL_EXT_control_flow_attributes : enable
#extension GL_EXT_shader_16bit_storage : require
#extension GL_EXT_shader_explicit_arithmetic_types_float16 : require

layout(push_constant) uniform parameter {
    uint tokens;      // queries in this dispatch, first_token is the first
    uint first_token;
    uint cells;       // keys and values
    uint chunks;      // of CHUNK cells
    uint parts;       // the cells are split between this many workgroups for the values
    uint q_token;     // strides, in 16 bytes
    uint q_head;
    uint k_cell;
    uint k_head;
    uint v_cell;
    uint v_head;
    uint dst_token;
    uint dst_head;
    uint mask_row;    // in f16
    float scale;
} p;

const uint CELLS = 8; // per invocation
const uint CHUNK = 128 * CELLS;
