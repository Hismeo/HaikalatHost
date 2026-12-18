package com.haikalat.host.renderer.api.asset;

public record Sprite(int texture, float u0, float v0, float u1, float v1) {
    public float u(float s) { return u0 + s * (u1 - u0); }
    public float v(float t) { return v0 + t * (v1 - v0); }
}
