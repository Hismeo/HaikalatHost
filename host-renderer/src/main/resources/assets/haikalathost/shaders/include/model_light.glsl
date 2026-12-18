// The two upper bytes are both zero for plain lightmap values, including fractional UVs.
float brightness(uvec2 halves) {
    uint high = (halves.x & 0xff00u) | ((halves.y & 0xff00u) << 8);
    uint low = (halves.x & 15u) | ((halves.y & 15u) << 4);
    return high == 0u ? 1.0 : uintBitsToFloat(0x3f800100u - (high | low));
}
