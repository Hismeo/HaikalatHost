uniform vec4 FogColor;
uniform vec2 FogRange;
uniform int Cylinder;
float fogDistance(vec3 p) {
    return Cylinder == 1 ? max(length(p.xz), abs(p.y)) : length(p);
}
vec4 fogged(vec4 color, float d) {
    if (d <= FogRange.x) return color;
    float amt = d >= FogRange.y ? 1.0 : smoothstep(FogRange.x, FogRange.y, d);
    return vec4(mix(color.rgb, FogColor.rgb, amt * FogColor.a), color.a);
}
