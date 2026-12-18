#version 450 core
#include <fog>
layout(binding=0) uniform sampler2D Density;
in vec2 uv;
in vec4 tint;
in float distanceToEye;
out vec4 color;
void main() {
    vec4 rgba = texture(Density, uv) * tint;
    if (rgba.a < 0.1) discard;
    color = fogged(rgba, distanceToEye);
}
