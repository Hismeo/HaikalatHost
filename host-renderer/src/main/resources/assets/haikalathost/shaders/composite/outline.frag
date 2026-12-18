#version 450 core
layout(binding=0) uniform sampler2D Mask;
out vec4 result;
const ivec2 offsets[4]=ivec2[](ivec2(-1,0),ivec2(1,0),ivec2(0,-1),ivec2(0,1));
void main() {
    ivec2 p=ivec2(gl_FragCoord.xy);
    vec4 middle=texelFetch(Mask,p,0);
    vec3 rgb=middle.rgb*middle.a;
    float edge=0;
    for (int i=0; i<4; ++i) {
        ivec2 q=clamp(p+offsets[i],ivec2(0),textureSize(Mask,0)-1);
        vec4 nearby=texelFetch(Mask,q,0);
        edge+=abs(nearby.a-middle.a);
        rgb+=nearby.rgb*nearby.a;
    }
    result=vec4(rgb*.2,clamp(edge,0,1));
}
