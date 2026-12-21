#version 450 core
layout(binding=0) uniform sampler2D Source;
uniform int Horizontal;
out vec4 result;
void main() {
    vec2 inv=1.0/vec2(textureSize(Source,0));
    vec2 stepUV=vec2(Horizontal,1-Horizontal)*inv;
    vec2 uv=gl_FragCoord.xy*inv;
    // The two bilinear taps and the final half tap normalize RGB only.
    // Alpha accumulates half the coverage of every texel in each direction.
    vec4 sum=texture(Source,uv-1.5*stepUV)+texture(Source,uv+.5*stepUV)+.5*texture(Source,uv+2.0*stepUV);
    vec4 soft=vec4(sum.rgb*.4,min(1.0,sum.a));
    if (Horizontal==0) {
        // Fold the final outline blit into the vertical pass, retaining the
        // RGBA8 rounding before its source-alpha blend on transparent black.
        soft=roundEven(soft*255.0)/255.0;
        soft.rgb*=soft.a;
    }
    result=soft;
}
