#version 450 core
#include <fog>
uniform vec4 Horizon;
in float distanceToEye;
out vec4 color;
void main() {
    color = fogged(Horizon, distanceToEye);
}
