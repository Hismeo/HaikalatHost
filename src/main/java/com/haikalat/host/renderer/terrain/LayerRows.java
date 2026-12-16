package com.haikalat.host.renderer.terrain;

import java.util.Arrays;

/** Occupancy of a single layer. Scans retain original row order, including reverse translucency. */
final class LayerRows {
    private final long[] bits;
    private int size;

    LayerRows(int capacity) { bits = new long[(capacity + 63) >>> 6]; }

    void clear() {
        Arrays.fill(bits, 0L);
        size = 0;
    }

    boolean isEmpty() { return size == 0; }

    void flip(int row) {
        long mask = 1L << row;
        int slot = row >>> 6;
        size += (bits[slot] & mask) == 0 ? 1 : -1;
        bits[slot] ^= mask;
    }

    static final class Scan {
        private long[] bits;
        private long pending;
        private int slot, step, stop;

        void start(LayerRows rows, int count, boolean reverse) {
            bits = rows.bits;
            int words = rows.isEmpty() ? 0 : (count + 63) >>> 6;
            pending = 0;
            slot = reverse ? words : -1;
            stop = reverse ? -1 : words;
            step = reverse ? -1 : 1;
        }

        int next() {
            while (pending == 0) {
                if (slot + step == stop) return -1;
                slot += step;
                long group = bits[slot];
                pending = step < 0 ? Long.reverse(group) : group;
            }
            int within = Long.numberOfTrailingZeros(pending);
            pending &= pending - 1;
            return (slot << 6) + (step < 0 ? 63 - within : within);
        }
    }
}
