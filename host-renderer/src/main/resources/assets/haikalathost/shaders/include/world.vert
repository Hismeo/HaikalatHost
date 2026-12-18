#version 450 core
#include <fog>
#include <model_light>
layout(location=0) in vec3 Position;
layout(location=1) in vec4 Color;
layout(location=2) in vec2 UV;
layout(location=3) in uvec2 PackedLight;
layout(binding=1) uniform sampler2D LightMap;
uniform mat4 View;
uniform mat4 Projection;
uniform int Lit;
out vec4 directionalTint;
out vec4 mapLight;
out vec4 tint;
out vec2 uv;
out float distanceToEye;
void main() {
    vec4 eye = View * vec4(Position, 1.0);
    gl_Position = Projection * eye;
    distanceToEye = fogDistance(Position);
    vec4 light = Lit != 0 ? texelFetch(LightMap, ivec2(PackedLight & 255u) >> 4, 0) : vec4(1.0);
    directionalTint = vec4(Color.rgb * brightness(PackedLight), Color.a);
    mapLight = light;
    tint = light * directionalTint;
    uv = UV;
}
