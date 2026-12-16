package com.haikalat.host.frontend.scene;

import java.util.BitSet;

/**
 * Face connectivity of a 16^3 section. Each queued span is a maximal horizontal
 * run of air. Its neighbours in the other two axes only need a one-cell overlap.
 * The visited set must match VisGraph even for a second call on the same graph.
 */
final class SectionFlood {
    private static final int WEST = 1, EAST = 2, NORTH = 4, SOUTH = 8, DOWN = 16, UP = 32;
    private static final byte[] EDGES = new byte[256];
    private static final long[] CONNECT = new long[64];

    static {
        for (int row = 0; row < EDGES.length; row++) {
            int z = row & 15, y = row >>> 4;
            EDGES[row] = (byte) ((z == 0 ? NORTH : z == 15 ? SOUTH : 0)
                    | (y == 0 ? DOWN : y == 15 ? UP : 0));
        }
        for (int mask = 1; mask < CONNECT.length; mask++) {
            for (int faces = mask; faces != 0; faces &= faces - 1) {
                CONNECT[mask] |= (long) mask << (6 * Integer.numberOfTrailingZeros(faces));
            }
        }
    }

    // At most eight disjoint air runs per 16-cell row. Mark the entire run on enqueue.
    private final int[] spans = new int[8 * 256];

    long resolve(BitSet visited) {
        long connected = 0;
        for (int row = 0; row < 4096; row += 16) {
            if (EDGES[row >>> 4] == 0) {
                if (!visited.get(row)) connected |= flood(visited, row);
                if (!visited.get(row + 15)) connected |= flood(visited, row + 15);
            } else {
                for (int i = visited.nextClearBit(row); i < row + 16; i = visited.nextClearBit(i + 1)) {
                    connected |= flood(visited, i);
                }
            }
        }
        return connected;
    }

    private long flood(BitSet visited, int seed) {
        int faces = 0, tail = 1;
        spans[0] = claim(visited, seed);
        for (int head = 0; head < tail; head++) {
            int span = spans[head];
            int start = span & 4095, end = span >>> 12;
            int edge = EDGES[start >>> 4];
            faces |= edge;
            if ((start & 15) == 0) faces |= WEST;
            if ((end & 15) == 0) faces |= EAST;
            if ((edge & NORTH) == 0) tail = visit(visited, tail, start - 16, end - 16);
            if ((edge & SOUTH) == 0) tail = visit(visited, tail, start + 16, end + 16);
            if ((edge & DOWN) == 0) tail = visit(visited, tail, start - 256, end - 256);
            if ((edge & UP) == 0) tail = visit(visited, tail, start + 256, end + 256);
        }
        return CONNECT[faces];
    }

    private int visit(BitSet visited, int tail, int start, int end) {
        for (int i = visited.nextClearBit(start); i < end; ) {
            int span = claim(visited, i);
            spans[tail++] = span;
            int next = span >>> 12;
            if (next >= end) break;
            i = visited.nextClearBit(next);
        }
        return tail;
    }

    /** Pack a 12-bit start and an exclusive end (possibly 4096). Never wrap X into Z. */
    private static int claim(BitSet visited, int air) {
        int start = Math.max(air & ~15, visited.previousSetBit(air - 1) + 1);
        int after = visited.nextSetBit(air + 1);
        int end = (air | 15) + 1;
        if (after >= 0 && after < end) end = after;
        visited.set(start, end);
        return start | (end << 12);
    }
}
