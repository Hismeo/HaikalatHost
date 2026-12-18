#version 450 core
#include <fog>
layout(binding=0) uniform sampler2D Surface;
uniform int Textured;
uniform float Opacity;
in vec4 tint;
in vec2 uv;
in float distanceToEye;
out vec4 color;
void main() {
    vec4 c = tint * (Textured == 0 ? vec4(1.0) : texture(Surface, uv));
    c.a *= Opacity;
    if (c.a <= 0.0) discard;
    color = fogged(c, distanceToEye);
}
