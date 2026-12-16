package com.haikalat.host.bridge.command;

import java.nio.ByteBuffer;

/** Benchmark-only alternative. Live batches keep their original index writer and callbacks. */
final class QuadIndices {
    static final int BYTES = 6 * Short.BYTES;

    private QuadIndices() {}

    /** The caller owns an exact little-endian span and a validated order of at most 16,384 quads. */
    static void write(ByteBuffer output, int[] order) {
        int at = output.position();
        for (int quad : order) {
            int base = quad * 4;
            int pair = base | base << 16;
            output.putInt(at, pair + 0x00010000);
            output.putInt(at + 4, pair + 0x00020002);
            output.putInt(at + 8, pair + 3);
            at += BYTES;
        }
    }
}
