package com.haikalat.check.performance;

import net.minecraft.client.renderer.chunk.VisibilitySet;
import net.minecraft.core.Direction;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.BitSet;
import java.util.Properties;

/** Worker-side input and two independent vanilla outputs. No Host classes on this class path. */
public final class VisibilityCapture {
    private static final Direction[] FACES = {Direction.WEST, Direction.EAST, Direction.NORTH,
            Direction.SOUTH, Direction.DOWN, Direction.UP};
    private static final int LIMIT = 2048;
    private static final ByteBuffer DATA = ByteBuffer.allocate(8 + LIMIT * (12 + 2 * 512))
            .putInt(0x48564731).putInt(0);
    private static volatile int count;

    private VisibilityCapture() {}

    public static boolean full() { return count == LIMIT; }

    public static synchronized void record(int empty, long[] input, BitSet visited, VisibilitySet result) {
        if (full()) return;
        long matrix = 0;
        for (int a = 0; a < 6; a++) {
            for (int b = 0; b < 6; b++) {
                if (result.visibilityBetween(FACES[a], FACES[b])) matrix |= 1L << (6 * a + b);
            }
        }
        DATA.putInt(empty).putLong(matrix);
        write(input);
        write(visited.toLongArray());
        count++;
    }

    private static void write(long[] words) {
        if (words.length > 64) throw new IllegalArgumentException("Oversize section");
        for (int i = 0; i < 64; i++) DATA.putLong(i < words.length ? words[i] : 0);
    }

    static synchronized void save(Properties info) throws IOException {
        if (count < 32) throw new IllegalStateException("Insufficient non-trivial stock visibility graphs");
        DATA.putInt(4, count);
        info.setProperty("traverse.visibility_graphs", Integer.toString(count));
        count = LIMIT;
        try (var output = Files.newOutputStream(Path.of("visibility.bin"))) {
            output.write(DATA.array(), 0, DATA.position());
        }
    }
}
