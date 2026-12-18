package com.haikalat.host.renderer.api.asset;

/** One face is a normal followed by four (x, y, z, u, v) tuples. Lengths are in blocks. */
public record Geometry(float[] data) {
    public static final int STRIDE = 23;
    public static final Geometry EMPTY = new Geometry(new float[0]);
    public Geometry {
        if (data.length % STRIDE != 0) throw new IllegalArgumentException("Incomplete model surface");
    }
}
