#version 450 core
#include <fog>
layout(binding=0) uniform sampler2D Albedo;
in vec4 tint;
in vec2 uv;
in float distanceToEye;
out vec4 result;
void main() {
    vec4 shadow = texture(Albedo, clamp(uv, 0.0, 1.0));
    result = fogged(shadow*tint, distanceToEye);
}
