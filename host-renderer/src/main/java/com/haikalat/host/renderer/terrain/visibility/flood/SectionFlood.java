package com.haikalat.host.renderer.terrain.visibility.flood;

/**
 * Face connectivity of a 16^3 section. Each queued span is a maximal horizontal
 * run of air. Its neighbours in the other two axes only need a one-cell overlap.
 * The visited set must match VisGraph even for a second call on the same graph.
 */
public final class SectionFlood {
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

    /** One 16-bit X mask per (Y,Z) row, indexed by Y * 16 + Z. Consumes the
     * builder's occupancy masks after geometry emission. Enclosed voids stay clear. */
    public long resolve(int[] occupied) {
        long connected = 0;
        for (int row = 0; row < 256; row++) {
            int boundary = EDGES[row] == 0 ? 0x8001 : 0xffff;
            for (int air = boundary & ~occupied[row]; air != 0; air = boundary & ~occupied[row]) {
                connected |= flood(occupied, row, Integer.lowestOneBit(air));
            }
        }
        return connected;
    }

    private long flood(int[] occupied, int row, int seed) {
        int faces = 0, tail = 1;
        spans[0] = claim(occupied, row, seed);
        for (int head = 0; head < tail; head++) {
            int span = spans[head];
            row = span >>> 16;
            int run = span & 0xffff;
            int edge = EDGES[row];
            faces |= edge;
            if ((run & 1) != 0) faces |= WEST;
            if ((run & 0x8000) != 0) faces |= EAST;
            if ((edge & NORTH) == 0) tail = visit(occupied, tail, row - 1, run);
            if ((edge & SOUTH) == 0) tail = visit(occupied, tail, row + 1, run);
            if ((edge & DOWN) == 0) tail = visit(occupied, tail, row - 16, run);
            if ((edge & UP) == 0) tail = visit(occupied, tail, row + 16, run);
        }
        return CONNECT[faces];
    }

    private int visit(int[] occupied, int tail, int row, int overlap) {
        int open = overlap & ~occupied[row];
        while (open != 0) {
            int span = claim(occupied, row, Integer.lowestOneBit(open));
            spans[tail++] = span;
            open &= ~span;
        }
        return tail;
    }

    // The two nearest blockers delimit a maximal run. Bit 16 is a sentinel, so
    // the difference still yields 0xffff for a completely open row.
    private static int claim(int[] occupied, int row, int bit) {
        int mask = occupied[row];
        int left = Integer.highestOneBit(mask & (bit - 1));
        int right = Integer.lowestOneBit((mask | 0x10000) & -bit);
        int run = right - (left == 0 ? 1 : left << 1);
        occupied[row] = mask | run;
        return row << 16 | run;
    }
}
