#define POSITION_TAILS
layout(std430, binding=1) readonly buffer Positions { uint packedWords[]; };

// Standard float3 input supplies w=1. On packed pages w overlaps the two light bytes.
// A marker denotes a relative word offset into this layer's lossless xyz tail.
void decodePosition(vec4 attributeValue, inout vec3 position, inout uvec2 light) {
    if (attributeValue.w != -65504.0) return;
    uint base = uint(gl_VertexID) * 5u;
    uint i = base + packedWords[base];
    position = uintBitsToFloat(uvec3(packedWords[i], packedWords[i+1u], packedWords[i+2u]));
    uint l = packedWords[base+1u];
    light = uvec2(l & 255u, (l >> 8u) & 255u);
}
