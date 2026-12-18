#version 450 core
layout(binding=0) uniform sampler2D Source;
uniform int Horizontal;
out vec4 result;
void main() {
    ivec2 axis=ivec2(Horizontal,1-Horizontal);
    ivec2 p=ivec2(gl_FragCoord.xy);
    vec4 sum=vec4(0);
    for (int i=-2; i<=2; ++i) sum+=texelFetch(Source,clamp(p+i*axis,ivec2(0),textureSize(Source,0)-1),0);
    result=sum*.2;
}
