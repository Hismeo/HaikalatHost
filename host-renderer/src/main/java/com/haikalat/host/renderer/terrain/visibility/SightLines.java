package com.haikalat.host.renderer.terrain.visibility;

import com.haikalat.host.renderer.api.input.Cell.Face;
import com.haikalat.host.renderer.api.input.FrameInput;
import com.haikalat.host.renderer.terrain.section.Section;
import java.util.Arrays;

/** Ray paths are indexed relative to the view grid. Translating the grid and eye together
 * preserves the paths, but never the set of cells reached by the flood. */
final class SightLines {
    private int[] starts = new int[0], samples = new int[8192];
    private byte[] flags = new byte[0];
    private int side, baseX, baseY, baseZ, top, used;
    private double eyeX, eyeY, eyeZ;
    private double localX, localZ;

    // Half-section camera steps invalidate the occlusion graph even when its root is unchanged.
    boolean sameRegion(FrameInput f) {
        return half(eyeX) == half(f.x()) && half(eyeY) == half(f.y()) && half(eyeZ) == half(f.z());
    }

    private static int half(double coordinate) { return (int)Math.floor(coordinate) >> 3; }

    boolean at(FrameInput f) {
        return side == 2*f.radius()+2 && baseY == f.minSection() && top == f.maxSection()
                && eyeX == f.x() && eyeY == f.y() && eyeZ == f.z();
    }

    void begin(FrameInput f) {
        int width = 2 * f.radius() + 2;
        int height = f.maxSection() - f.minSection() + 1;
        int count = Math.multiplyExact(Math.multiplyExact(width, width), height);
        int left = f.sectionX() - f.radius(), back = f.sectionZ() - f.radius();
        double offsetX = f.x() - left * 16.0, offsetZ = f.z() - back * 16.0;
        boolean moved = side != width || baseY != f.minSection() || top != f.maxSection()
                || localX != offsetX || eyeY != f.y() || localZ != offsetZ;
        if (count > flags.length) {
            flags = new byte[count];
            starts = new int[count];
        } else {
            Arrays.fill(flags, 0, count, (byte)0);
            if (moved) Arrays.fill(starts, 0, count, 0);
        }
        if (moved) used = 0;
        side = width;
        baseX = left;
        baseZ = back;
        localX = offsetX;
        localZ = offsetZ;
        baseY = f.minSection();
        top = f.maxSection();
        eyeX = f.x();
        eyeY = f.y();
        eyeZ = f.z();
    }

    private int cell(int x, int y, int z) {
        return ((y - baseY) * side + z - baseZ) * side + x - baseX;
    }

    void visit(Section s) { flags[cell(s.x, s.y, s.z)] = 1; }
    void forget(Section s) { flags[cell(s.x, s.y, s.z)] = 0; }

    /** Monotone exits share the outer corner of the source cell. Only the positive
     * exit on an axis aligned with the eye starts on the other side of that cell.
     * A ray runs inward, so visiting another exit cannot change any of its samples. */
    int outgoing(Section from, int exits, int cx, int cy, int cz) {
        int a = from.x + (from.x > cx ? 1 : 0);
        int b = from.y + (from.y > cy ? 1 : 0);
        int c = from.z + (from.z > cz ? 1 : 0);
        int split = exits & ((from.x == cx ? Face.EAST.bit : 0)
                | (from.y == cy ? Face.UP.bit : 0) | (from.z == cz ? Face.SOUTH.bit : 0));
        if (split == 0) return supported(a,b,c) ? exits : 0;
        int shared = exits & ~split;
        int result = shared != 0 && supported(a,b,c) ? shared : 0;
        if ((split & Face.EAST.bit) != 0 && supported(a+1,b,c)) result |= Face.EAST.bit;
        if ((split & Face.UP.bit) != 0 && supported(a,b+1,c)) result |= Face.UP.bit;
        if ((split & Face.SOUTH.bit) != 0 && supported(a,b,c+1)) result |= Face.SOUTH.bit;
        return result;
    }

    private boolean supported(int a, int b, int c) {
        int key = cell(a, b, c);
        if (starts[key] == 0) {
            starts[key] = used + 1;
            trace((a-baseX) * 16, b * 16, (c-baseZ) * 16);
        }
        for (int i = starts[key] - 1; samples[i] >= 0; i++) {
            if (flags[samples[i]] == 0) return false;
        }
        return true;
    }

    private void trace(double x, double y, double z) {
        double dx = localX-x, dy = eyeY-y, dz = localZ-z;
        double length = Math.sqrt(dx*dx + dy*dy + dz*dz);
        if (length > 60) {
            double step = 28.0 / length;
            dx *= step;
            dy *= step;
            dz *= step;
            for (; length > 60; length -= 28) {
                x += dx;
                y += dy;
                z += dz;
                if (y < baseY * 16 || y > top * 16) break;
                int row = ((int)Math.floor(y) >> 4) - baseY;
                add((row * side + ((int)Math.floor(z) >> 4)) * side + ((int)Math.floor(x) >> 4));
            }
        }
        add(-1);
    }

    private void add(int sample) {
        if (used == samples.length) samples = Arrays.copyOf(samples, used * 2);
        samples[used++] = sample;
    }
}
