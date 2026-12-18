#version 450 core
#include <fog>
#include <model_light>
layout(location=0) in vec3 Position;
layout(location=1) in vec2 UV;
layout(location=2) in float Direction;
layout(location=3) in vec3 LocalX;
layout(location=4) in vec3 LocalY;
layout(location=5) in vec3 LocalZ;
layout(location=6) in vec3 Translation;
layout(location=7) in vec4 Color;
layout(location=8) in uvec4 AxisXY;
layout(location=9) in uvec2 AxisZ;
layout(binding=1) uniform sampler2D LightMap;
uniform mat4 View;
uniform mat4 Projection;
uniform int Lit;
out vec4 directionalTint;
out vec4 tint;
out vec4 mapLight;
out vec2 uv;
out float distanceToEye;
void main() {
    // Preserve the CPU transform's addition order before applying the shared view.
    precise vec3 point = LocalX * Position.x +
            (LocalY * Position.y + (LocalZ * Position.z + Translation));
    vec4 eye = View * vec4(point, 1.0);
    gl_Position = Projection * eye;
    distanceToEye = fogDistance(point);
    int side = int(Direction);
    uint packedLight = side < 4 ? AxisXY[side] : AxisZ[side-4];
    uvec2 halves = uvec2(packedLight & 65535u, packedLight >> 16u);
    vec4 light = Lit != 0 ? texelFetch(LightMap, ivec2(halves & 255u) >> 4, 0) : vec4(1.0);
    directionalTint = vec4(Color.rgb * brightness(halves), Color.a);
    tint = light * directionalTint;
    mapLight = light;
    uv=UV;
}
