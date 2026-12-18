package com.haikalat.host.renderer.scene;

/** Visual phases use a 16-bit turn. Truncation happens after the quarter-turn offset for cosine. */
public final class GameAngles {
    private static final float UNITS = 65536f / (float)(2 * Math.PI);

    public static float sin(float radians) { return sample((int)(radians * UNITS)); }
    public static float cos(float radians) { return sample((int)(radians * UNITS + 16384f)); }

    // Sparse animation and flowing-surface samples don't need a second 256 KiB lookup table.
    private static float sample(int phase) {
        return (float)Math.sin((phase & 0xffff) * (Math.PI / 32768.0));
    }

    private GameAngles() {}
}
