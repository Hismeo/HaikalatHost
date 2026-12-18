package com.haikalat.host.renderer.scene;

/** Packed colors use RGBA byte order in native vertex memory. */
public final class Color {
    public static int rgba(float r, float g, float b, float a) {
        return channel(r) | channel(g) << 8 | channel(b) << 16 | channel(a) << 24;
    }
    public static int rgb(int rgb) { return argb(rgb | 0xff000000); }
    public static int argb(int argb) {
        return argb & 0xff00ff00 | (argb & 255) << 16 | argb >>> 16 & 255;
    }
    public static int alpha(int abgr, float alpha) { return abgr & 0xffffff | channel(alpha) << 24; }
    public static int shade(int abgr, float shade) {
        return abgr & 0xff000000 | (int)((abgr & 255) * shade)
                | (int)((abgr >>> 8 & 255) * shade) << 8 | (int)((abgr >>> 16 & 255) * shade) << 16;
    }
    public static int multiply(int a, int b) {
        int result = 0;
        for (int i = 0; i < 32; i += 8) result |= ((a >>> i & 255) * (b >>> i & 255) / 255) << i;
        return result;
    }
    public static int channel(float value) { return Math.clamp((int)(value * 255f), 0, 255); }
    private Color() {}
}
