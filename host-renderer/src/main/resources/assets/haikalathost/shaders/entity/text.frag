#version 450 core
#include <fog>
layout(binding=0) uniform sampler2D Font;
in vec4 tint;
in vec2 uv;
in float distanceToEye;
out vec4 result;
void main() {
    float coverage=texture(Font,uv).r;
    if (coverage < .01) discard;
    result=fogged(vec4(tint.rgb,tint.a*coverage),distanceToEye);
}
