#version 450 core
#include <fog>
layout(binding=0) uniform sampler2D Albedo;
uniform mat4 Projection;
in vec4 tint;
in vec2 uv;
out vec4 result;

void main() {
    // A beam may extend well beyond the far plane. Use projected depth at the
    // fragment instead of interpolating distances between its endpoints.
    float depth = 1.0 - 2.0 * gl_FragCoord.z;
    float distanceToView = -Projection[3].z / (depth - Projection[2].z);
    result = fogged(texture(Albedo, uv) * tint, distanceToView);
}
