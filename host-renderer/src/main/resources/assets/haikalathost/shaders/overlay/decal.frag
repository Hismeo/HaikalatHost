#version 450 core
layout(binding=0) uniform sampler2D Crack;
in vec2 uv;
out vec4 result;
void main() {
    vec4 pixel=texture(Crack,uv);
    if (pixel.a < .1) discard;
    result=pixel;
    gl_FragDepth=max(0.0,gl_FragCoord.z-0.000002);
}
