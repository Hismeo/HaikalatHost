package com.haikalat.host.renderer.api.input;

import org.joml.Matrix4fc;
import org.joml.Quaternionfc;

/** Borrowed for one render-thread view. Coordinates stay double until made camera-relative. */
public record FrameInput(double x, double y, double z, float tick, int ticks, float distance,
                         int radius, int minSection, int maxSection, boolean smartCulling,
                         Matrix4fc view, Matrix4fc projection, Quaternionfc rotation,
                         int blockAtlas, int lightmap, boolean mipmaps, boolean debug) {
    public FrameInput {
        if (radius < 1 || maxSection <= minSection) throw new IllegalArgumentException("Invalid view volume");
    }

    public int sectionX() { return (int) Math.floor(x) >> 4; }
    public int sectionY() { return (int) Math.floor(y) >> 4; }
    public int sectionZ() { return (int) Math.floor(z) >> 4; }
    public float time() { return ticks + tick; }
}
