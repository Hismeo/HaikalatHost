#version 450 core
layout(binding=0) uniform sampler2D Surface;
uniform int Textured;
uniform float Opacity;
in vec4 tint;
in vec2 uv;
out vec4 color;
void main() {
    vec4 texel = Textured == 0 ? vec4(1.0) : texture(Surface, uv);
    if ((Textured == 0 ? tint.a : texel.a) == 0.0) discard;
    color = tint * texel;
    color.a *= Opacity;
}
