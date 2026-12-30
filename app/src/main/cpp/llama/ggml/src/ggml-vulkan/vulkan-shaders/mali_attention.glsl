// Attention for Mali (ggml-vulkan-mali.h): f16 keys and values of 128 elements, 4 query heads per key/value head.
// The 16 invocations of a warp hold 8 elements each, so a warp loads a whole key or value with one contiguous load.
#extension GL_EXT_control_flow_attributes : enable

layout(push_constant) uniform parameter {
    uint tokens;      // queries in this dispatch, first_token is the first
    uint first_token;
    uint cells;       // keys and values
    uint chunk;       // cells per partial result
    uint q_token;     // strides, all in 16 bytes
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

// A partial result: exponent bases and weight sums of query heads 0-1 and 2-3, then 4 x 128 weighted values.
const uint PARTIAL = 2 + 4 * 32;
