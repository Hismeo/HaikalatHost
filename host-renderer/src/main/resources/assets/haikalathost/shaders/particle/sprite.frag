#version 450 core
#include <fog>
layout(binding=0) uniform sampler2D Atlas;
in vec4 tint;
in vec2 uv;
in float distanceToEye;
out vec4 result;
void main() {
    vec4 color = texture(Atlas,uv)*tint;
    if (color.a < .1) discard;
    result = fogged(color,distanceToEye);
}
