#version 450 core
#include <fog>
layout(binding=0) uniform sampler2D Atlas;
uniform int Layer;
in float distanceToEye;
in vec4 tint;
in vec2 uv;
out vec4 result;
void main() {
    vec4 color = texture(Atlas, uv) * tint;
    if ((Layer == 1 && color.a < 0.5) || ((Layer == 2 || Layer == 4) && color.a < 0.1)) discard;
    result = fogged(color, distanceToEye);
}
