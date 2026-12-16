package com.haikalat.host.frontend.scene;

import com.haikalat.benchmark.api.BenchmarkPreset;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.BitSet;
import java.util.List;

/** Replay non-trivial sections against the unmodified client's connectivity and visited bits. */
public final class SectionVisibilityPreset implements BenchmarkPreset.WithInput {
    @Override public String id() { return "host-section-visibility"; }
    @Override public List<String> variants() { return List.of("cells", "spans"); }

    private record Sample(BitSet input, BitSet visited, long matrix) {}

    @Override public Workload open(String variant, InputStream input) throws IOException {
        if (!variants().contains(variant)) throw new IllegalArgumentException(variant);
        var data = new DataInputStream(input);
        if (data.readInt() != 0x48564731) throw new IOException("Expected HVG1 visibility capture");
        int count = data.readInt();
        if (count < 32 || count > 2048) throw new IOException("Invalid section count");
        Sample[] samples = new Sample[count];
        for (int i = 0; i < count; i++) {
            int empty = data.readInt();
            long matrix = data.readLong();
            var opaque = bits(data);
            var visited = bits(data);
            if (empty <= 0 || empty > 3840 || empty != 4096 - opaque.cardinality() || matrix >>> 36 != 0)
                throw new IOException("Invalid section at " + i);
            samples[i] = new Sample(opaque, visited, matrix);
        }
        if (data.read() != -1) throw new IOException("Trailing visibility data");
        return new Replay(samples, variant.equals("spans"));
    }

    private static BitSet bits(DataInputStream data) throws IOException {
        long[] words = new long[64];
        for (int i = 0; i < words.length; i++) words[i] = data.readLong();
        return BitSet.valueOf(words);
    }

    private static final class Replay implements Workload {
        private final Sample[] samples;
        private final boolean spans;
        private final SectionFlood flood = new SectionFlood();
        private final Cells cells = new Cells();
        private final BitSet working = new BitSet(4096);
        private int index;

        Replay(Sample[] samples, boolean spans) {
            this.samples = samples;
            this.spans = spans;
            for (int i = 0; i < samples.length; i++) validate(execute());
        }

        @Override public void reset() { index = 0; }

        @Override public long execute() {
            if (index == samples.length) index = 0;
            working.clear();
            working.or(samples[index++].input);
            return spans ? flood.resolve(working) : cells.resolve(working);
        }

        @Override public void validate(long result) {
            var sample = samples[index - 1];
            if (result != sample.matrix || !working.equals(sample.visited))
                throw new IllegalStateException("Visibility or visited bits differ for section " + (index - 1));
        }
    }

    /** Prior Host candidate. One primitive queue entry per cell, with precomputed edge flags. */
    private static final class Cells {
        private final byte[] boundary = new byte[4096];
        private final int[] seeds = new int[4096 - 14 * 14 * 14], queue = new int[4096];

        Cells() {
            int count = 0;
            for (int i = 0; i < 4096; i++) {
                int x = i & 15, z = (i >> 4) & 15, y = i >> 8;
                int mask = (x == 0 ? 1 : x == 15 ? 2 : 0) | (z == 0 ? 4 : z == 15 ? 8 : 0)
                        | (y == 0 ? 16 : y == 15 ? 32 : 0);
                boundary[i] = (byte) mask;
                if (mask != 0) seeds[count++] = i;
            }
        }

        long resolve(BitSet visited) {
            long connected = 0;
            for (int seed : seeds) {
                if (visited.get(seed)) continue;
                int faces = 0, tail = enqueue(visited, 0, seed);
                for (int head = 0; head < tail; head++) {
                    int i = queue[head];
                    int edge = boundary[i];
                    faces |= edge;
                    if ((edge & 1) == 0) tail = enqueue(visited, tail, i - 1);
                    if ((edge & 2) == 0) tail = enqueue(visited, tail, i + 1);
                    if ((edge & 4) == 0) tail = enqueue(visited, tail, i - 16);
                    if ((edge & 8) == 0) tail = enqueue(visited, tail, i + 16);
                    if ((edge & 16) == 0) tail = enqueue(visited, tail, i - 256);
                    if ((edge & 32) == 0) tail = enqueue(visited, tail, i + 256);
                }
                for (int a = faces; a != 0; a &= a - 1)
                    connected |= (long) faces << (6 * Integer.numberOfTrailingZeros(a));
            }
            return connected;
        }

        private int enqueue(BitSet visited, int tail, int i) {
            if (!visited.get(i)) {
                visited.set(i);
                queue[tail++] = i;
            }
            return tail;
        }
    }
}
