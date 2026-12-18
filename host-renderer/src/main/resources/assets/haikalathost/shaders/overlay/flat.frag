#version 450 core
#include <fog>
in vec4 tint;
in float distanceToEye;
out vec4 result;
void main() {
    result=fogged(tint,distanceToEye);
    gl_FragDepth=max(0.0,gl_FragCoord.z-0.000001);
}
