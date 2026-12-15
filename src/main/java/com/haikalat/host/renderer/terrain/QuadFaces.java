package com.haikalat.host.renderer.terrain;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Back-face candidates from actual block positions, never from a model's declared normal.
 * Unclassified quads stay in place. Each bit pair is the negative and positive axis direction.
 */
final class QuadFaces {
    static final int MAX_VERTICES = 1 << 16;
    static final int SEQUENTIAL_INDICES = MAX_VERTICES / 4 * 6;
    private static final int STRIDE = 32;
    private final byte[] faces;
    private final int[] counts = new int[6];
    private int directions;

    private QuadFaces(int quads) { faces = new byte[quads]; }

    static QuadFaces read(ByteBuffer vertices, int count) {
        if (count <= 0 || count > MAX_VERTICES || (count & 3) != 0 || vertices.remaining() != count * STRIDE) return null;
        var result = new QuadFaces(count / 4);
        int at = vertices.position();
        int classified = 0;
        for (int i = 0; i < result.faces.length; i++, at += 4 * STRIDE) {
            int face = classify(vertices, at);
            if (face >= 0) {
                result.faces[i] = (byte) (1 << face);
                result.counts[face]++;
                classified++;
            }
        }
        if (classified == 0) return null;
        for (int i = 0; i < 6; i++) if (result.counts[i] != 0) result.directions |= 1 << i;
        if (classified < result.faces.length) result.directions |= 64; // unclassified, never hidden
        return result;
    }

    private static int classify(ByteBuffer b, int a) {
        float x = b.getFloat(a);
        if (x == b.getFloat(a + STRIDE) && x == b.getFloat(a + 2 * STRIDE) && x == b.getFloat(a + 3 * STRIDE))
            return rectangle(b, x, a + 4, a + 8, 0);
        float y = b.getFloat(a + 4);
        if (y == b.getFloat(a + STRIDE + 4) && y == b.getFloat(a + 2 * STRIDE + 4) && y == b.getFloat(a + 3 * STRIDE + 4))
            return rectangle(b, y, a + 8, a, 2);
        float z = b.getFloat(a + 8);
        if (z == b.getFloat(a + STRIDE + 8) && z == b.getFloat(a + 2 * STRIDE + 8) && z == b.getFloat(a + 3 * STRIDE + 8))
            return rectangle(b, z, a, a + 4, 4);
        return -1;
    }

    // Require two non-degenerate triangles with the same winding on a large, axis-aligned
    // rectangle inside the section. Keep sloped, twisted, tiny and non-finite geometry.
    private static int rectangle(ByteBuffer b, float plane, int u, int v, int axis) {
        float u0 = b.getFloat(u), v0 = b.getFloat(v);
        float u2 = b.getFloat(u + 2 * STRIDE), v2 = b.getFloat(v + 2 * STRIDE);
        if (!(plane >= 0 && plane <= 16 && u0 >= 0 && u0 <= 16 && u2 >= 0 && u2 <= 16
                && v0 >= 0 && v0 <= 16 && v2 >= 0 && v2 <= 16
                && Math.abs(u2 - u0) >= .5f && Math.abs(v2 - v0) >= .5f)) return -1;
        float u1 = b.getFloat(u + STRIDE), v1 = b.getFloat(v + STRIDE);
        float u3 = b.getFloat(u + 3 * STRIDE), v3 = b.getFloat(v + 3 * STRIDE);
        boolean positive = (u2 > u0) == (v2 > v0);
        if (u1 == u2 && v1 == v0 && u3 == u0 && v3 == v2) return axis + (positive ? 1 : 0);
        if (u1 == u0 && v1 == v2 && u3 == u2 && v3 == v0) return axis + (positive ? 0 : 1);
        return -1;
    }

    static boolean ordinaryEye(double x, double y, double z) {
        return Math.abs(x) <= 31_000_000 && Math.abs(y) <= 31_000_000 && Math.abs(z) <= 31_000_000;
    }

    static int cell(double position) { return (int) Math.floor(position / 16.0); }

    // Skip only across a whole intervening cell. The proof remains valid for every
    // eye position in the original cell, with additional room for camera bobbing.
    static int away(int x, int y, int z, int cx, int cy, int cz) {
        // Fail closed for custom origins and distant geometry outside ordinary render distances.
        if (((x | y | z) & 15) != 0) return 0;
        int dx = (x >> 4) - cx, dy = (y >> 4) - cy, dz = (z >> 4) - cz;
        if (dx < -64 || dx > 64 || dy < -64 || dy > 64 || dz < -64 || dz > 64) return 0;
        return side(dx) | side(dy) << 2 | side(dz) << 4;
    }

    private static int side(int delta) {
        return delta < -1 ? 1 : delta > 1 ? 2 : 0;
    }

    int relevant(int mask) { return directions & mask & 63; }
    boolean entirelyHidden(int mask) { return relevant(mask) == directions; }

    int remaining(int mask) {
        int kept = faces.length;
        for (int bits = mask & 63; bits != 0; bits &= bits - 1) kept -= counts[Integer.numberOfTrailingZeros(bits)];
        return kept;
    }

    /** Write each surviving (0,1,2,2,3,0) in original order, with indices local to the VBO. */
    void write(ByteBuffer out, int mask) {
        boolean packed = out.order() == ByteOrder.LITTLE_ENDIAN;
        for (int i = 0; i < faces.length; i++) {
            if ((faces[i] & mask) != 0) continue;
            int base = 4 * i;
            if (packed) {
                // No lane can overflow: the largest base is 65532.
                long lanes = 0x0001_0001_0001_0001L * base;
                out.putLong(lanes + 0x0002_0002_0001_0000L).putInt((int) lanes + 3);
            } else {
                out.putShort((short) base).putShort((short) (base + 1)).putShort((short) (base + 2))
                        .putShort((short) (base + 2)).putShort((short) (base + 3)).putShort((short) base);
            }
        }
    }
}
