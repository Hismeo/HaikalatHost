#version 450 core
#include <fog>
#include <model_light>
layout(location=0) in vec4 Endpoints;
layout(location=1) in vec2 Heights;
layout(location=2) in vec4 Bounds;
layout(location=3) in vec4 Color;
layout(location=4) in uvec2 PackedLight;
layout(binding=1) uniform sampler2D LightMap;
uniform mat4 View;
uniform mat4 Projection;
uniform int Lit;
out vec4 tint;
out vec2 uv;
out float distanceToEye;
void main() {
    int i=gl_VertexID;
    bool left=i==0 || i==3;
    vec2 side=left ? Endpoints.xy : Endpoints.zw;
    vec3 position=vec3(side.x, i<2 ? Heights.x : Heights.y, side.y);
    vec4 eye=View*vec4(position,1.0);
    gl_Position=Projection*eye;
    distanceToEye=fogDistance(position);
    vec4 light=Lit!=0 ? texelFetch(LightMap,ivec2(PackedLight & 255u)>>4,0) : vec4(1.0);
    tint=light*vec4(Color.rgb*brightness(PackedLight),Color.a);
    uv=vec2(left ? Bounds.x : Bounds.z, i<2 ? Bounds.y : Bounds.w);
}
