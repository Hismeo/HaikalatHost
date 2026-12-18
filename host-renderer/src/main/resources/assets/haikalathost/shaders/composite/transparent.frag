#version 450 core
layout(binding=0) uniform sampler2D Source[12];
out vec4 result;
void main() {
    ivec2 p=ivec2(gl_FragCoord.xy);
    float limit=texelFetch(Source[1],p,0).r;
    vec3 background=texelFetch(Source[0],p,0).rgb;
    vec4 layer[5];
    float depth[5];
    int n=0;
    // Keep samples in front of the solid scene. Equal depths preserve the stage order.
    for (int i=2; i<12; i+=2) {
        vec4 color=texelFetch(Source[i],p,0);
        float z=texelFetch(Source[i+1],p,0).r;
        if (color.a<=0.0 || z>limit) continue;
        int j=n++;
        while (j>0 && z>depth[j-1]) {
            depth[j]=depth[j-1];
            layer[j]=layer[j-1];
            j--;
        }
        depth[j]=z;
        layer[j]=color;
    }
    for (int j=0; j<n; ++j) background=layer[j].rgb+background*(1.0-layer[j].a);
    result=vec4(background,1);
}
