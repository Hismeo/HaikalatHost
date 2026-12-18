#version 450 core
#include <fog>
#include <positions>
layout(location=0) in vec4 Position;
layout(location=1) in vec4 Color;
layout(location=2) in vec2 UV;
layout(location=3) in uvec2 Light;
layout(location=4) in vec3 Section;
layout(binding=1) uniform sampler2D LightMap;
uniform mat4 View;
uniform mat4 Projection;
uniform vec3 Eye;
uniform vec3 OriginShift;
out float distanceToEye;
out vec4 tint;
out vec2 uv;
void main() {
    vec3 position = Position.xyz;
    uvec2 light = Light;
#ifdef POSITION_TAILS
    decodePosition(Position, position, light);
#endif
    // Subtract exact section-grid integers before introducing the fractional camera.
    precise vec3 grid = Section - OriginShift;
    precise vec3 delta = grid - Eye;
    vec3 relative = position + delta;
    gl_Position = Projection * View * vec4(relative, 1.0);
    distanceToEye = fogDistance(relative);
    tint = Color * texture(LightMap, clamp(vec2(light) / 256.0, vec2(0.03125), vec2(0.96875)));
    uv = UV;
}
