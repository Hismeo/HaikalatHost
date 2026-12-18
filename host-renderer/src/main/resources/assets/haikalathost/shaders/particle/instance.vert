#version 450 core
#include <fog>
#include <model_light>
layout(location=0) in vec4 CenterSize;
layout(location=1) in vec3 Corner0;
layout(location=2) in vec3 Corner1;
layout(location=3) in vec4 Color;
layout(location=4) in uvec2 PackedLight;
layout(location=5) in vec4 Bounds;
layout(binding=1) uniform sampler2D LightMap;
uniform mat4 View;
uniform mat4 Projection;
uniform int Lit;
out vec4 tint;
out vec2 uv;
out float distanceToEye;
void main() {
    int i = gl_VertexID;
    vec3 unit = (i & 1) == 0 ? Corner0 : Corner1;
    if (i >= 2) unit = -unit;
    // Match the two independently rounded operations of the CPU billboard.
    precise vec3 scaled = unit * CenterSize.w;
    precise vec3 position = scaled + CenterSize.xyz;
    vec4 eye = View * vec4(position, 1.0);
    gl_Position = Projection * eye;
    distanceToEye = fogDistance(position);
    vec4 light = Lit != 0 ? texelFetch(LightMap, ivec2(PackedLight & 255u) >> 4, 0) : vec4(1.0);
    tint = light * vec4(Color.rgb * brightness(PackedLight), Color.a);
    uv = vec2(i < 2 ? Bounds.z : Bounds.x, i == 0 || i == 3 ? Bounds.w : Bounds.y);
}
