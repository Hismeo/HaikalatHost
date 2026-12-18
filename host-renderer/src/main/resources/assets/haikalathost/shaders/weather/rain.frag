#version 450 core
#include <fog>
layout(binding=0) uniform sampler2D Surface;
uniform int Textured;
in vec4 tint;
in vec2 uv;
in float distanceToEye;
out vec4 color;
void main() {
    vec4 c = tint * (Textured == 0 ? vec4(1.0) : texture(Surface, uv));
    if (c.a < 0.1) discard;
    color = fogged(c, distanceToEye);
}
