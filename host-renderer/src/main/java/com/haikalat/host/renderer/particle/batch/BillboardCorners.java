package com.haikalat.host.renderer.particle.batch;

import org.joml.Quaternionf;
import org.joml.Vector3f;

/** Builder-local scratch. A camera-facing run can share rotated unit corners, never position or size. */
public final class BillboardCorners {
    private final Vector3f[] corners = {new Vector3f(), new Vector3f(), new Vector3f(), new Vector3f()};
    private final Vector3f vertex = new Vector3f();
    private int x, y, z, w;
    private boolean valid,complete;

    public void rotate(Quaternionf q) { rotate(q,false); }

    public void rotate(Quaternionf q,boolean pairOnly) {
        int a = Float.floatToRawIntBits(q.x), b = Float.floatToRawIntBits(q.y);
        int c = Float.floatToRawIntBits(q.z), d = Float.floatToRawIntBits(q.w);
        if (valid && (complete || pairOnly) && x == a && y == b && z == c && w == d) return;
        corners[0].set(1, -1, 0).rotate(q);
        corners[1].set(1, 1, 0).rotate(q);
        complete=!pairOnly;
        if (complete) {
            corners[2].set(-1, 1, 0).rotate(q);
            corners[3].set(-1, -1, 0).rotate(q);
        }
        x = a;
        y = b;
        z = c;
        w = d;
        valid = true;
    }

    public org.joml.Vector3fc unit(int corner) { return corners[corner]; }

    /** Same JOML operations and rounding as the billboard input, with a borrowed result. */
    public Vector3f vertex(int corner, float size, float x, float y, float z) {
        return vertex.set(corners[corner]).mul(size).add(x, y, z);
    }

    public static int rgba(float r, float g, float b, float a) {
        return ((int) (r * 255) & 255) | ((int) (g * 255) & 255) << 8
                | ((int) (b * 255) & 255) << 16 | (int) (a * 255) << 24;
    }

}
