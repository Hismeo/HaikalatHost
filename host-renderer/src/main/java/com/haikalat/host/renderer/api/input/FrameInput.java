package com.haikalat.host.renderer.api.input;

import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Quaternionf;
import org.joml.Quaternionfc;

/** Matrices and rotation belong to one CPU page. Coordinates stay double until made camera-relative. */
public record FrameInput(double x, double y, double z, float tick, int ticks, float distance,
                         int radius, int minSection, int maxSection, boolean smartCulling,
                         Matrix4fc view, Matrix4fc projection, Quaternionfc rotation,
                         int blockAtlas, int lightmap, boolean mipmaps, boolean debug) {
    public FrameInput {
        if (radius < 1 || maxSection <= minSection) throw new IllegalArgumentException("Invalid view volume");
    }

    /** Only copy values a synchronous listener actually changed. Earlier passes keep their snapshot. */
    public FrameInput refresh(Matrix4fc nextView, Matrix4fc nextProjection, Quaternionfc nextRotation) {
        boolean sameView = view.equals(nextView);
        boolean sameProjection = projection.equals(nextProjection);
        boolean sameRotation = rotation.equals(nextRotation);
        if (sameView && sameProjection && sameRotation) return this;
        return new FrameInput(x, y, z, tick, ticks, distance, radius, minSection, maxSection, smartCulling,
                sameView ? view : new Matrix4f(nextView), sameProjection ? projection : new Matrix4f(nextProjection),
                sameRotation ? rotation : new Quaternionf(nextRotation), blockAtlas, lightmap, mipmaps, debug);
    }

    public int sectionX() { return (int) Math.floor(x) >> 4; }
    public int sectionY() { return (int) Math.floor(y) >> 4; }
    public int sectionZ() { return (int) Math.floor(z) >> 4; }
    public float time() { return ticks + tick; }
}
