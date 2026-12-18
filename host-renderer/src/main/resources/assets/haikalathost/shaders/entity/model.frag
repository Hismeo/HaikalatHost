#version 450 core
#include <fog>
layout(binding=0) uniform sampler2D Albedo;
uniform int Textured;
uniform int Overlay;
in vec4 directionalTint;
in vec4 mapLight;
in vec2 uv;
in float distanceToEye;
out vec4 result;
void main() {
    vec4 texel = Textured != 0 ? texture(Albedo,uv) : vec4(1.0);
    if (texel.a < .1) discard;
    vec4 base = texel * directionalTint;
    if (Overlay < 0) base.rgb = mix(vec3(1.0,0.0,0.0),base.rgb,178.0/255.0);
    if (Overlay > 0) base.rgb = mix(vec3(1.0),base.rgb,float(255-Overlay)/255.0);
    result = fogged(base*mapLight,distanceToEye);
}
