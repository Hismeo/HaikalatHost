#version 450 core
#include <fog>
layout(location=0) in vec3 Position;
uniform mat4 View;
uniform mat4 Projection;
out float distanceToEye;
void main() {
    // Preserve projection × view first. Factoring out the eye-space vector shifts the fog interpolation.
    gl_Position = Projection * View * vec4(Position, 1.0);
    distanceToEye = fogDistance(Position);
}
