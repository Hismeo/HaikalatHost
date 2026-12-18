#version 450 core
layout(binding=0) uniform sampler2D Albedo;
uniform int Textured;
in vec4 tint;
in vec2 uv;
out vec4 result;
void main() {
    if (Textured != 0 && texture(Albedo,uv).a < .1) discard;
    result=tint;
}
