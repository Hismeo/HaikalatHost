#version 450 core
uniform vec4 Brightness;
out vec4 color;
void main() { color = Brightness; }
