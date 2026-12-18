#version 450 core
#include <fog>
layout(location=0) in vec3 Cell;
layout(location=2) in vec2 TexCoord;
layout(location=3) in uvec2 Face;
uniform mat4 View, Projection;
uniform float BaseHeight;
uniform vec2 Scroll;
uniform vec4 CloudColor;
out vec4 tint;
out vec2 uv;
out float distanceToEye;
const float shade[4] = float[](0.7, 0.8, 0.9, 1.0);
void main() {
    vec4 eye = View * vec4(Cell.x, BaseHeight + Cell.y, Cell.z, 1.0);
    gl_Position = Projection * eye;
    distanceToEye = fogDistance(eye.xyz);
    uv = TexCoord + Scroll;
    // The color is quantized after applying directional shade.
    tint = vec4(floor(CloudColor.rgb * shade[Face.x] * 255.0) / 255.0, CloudColor.a);
}
