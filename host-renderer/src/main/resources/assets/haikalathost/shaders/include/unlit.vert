#version 450 core
#include <fog>
layout(location=0) in vec3 Position;
layout(location=1) in vec4 Color;
layout(location=2) in vec2 UV;
uniform mat4 View;
uniform mat4 Projection;
out vec4 tint;
out vec2 uv;
out float distanceToEye;
void main() {
    gl_Position = Projection * View * vec4(Position, 1.0);
    tint = Color;
    uv = UV;
    distanceToEye = fogDistance(Position);
}
