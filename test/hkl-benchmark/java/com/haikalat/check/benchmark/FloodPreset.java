package com.haikalat.check.benchmark;

import com.haikalat.benchmark.api.BenchmarkPreset;
import com.haikalat.host.renderer.terrain.visibility.flood.SectionFlood;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.BitSet;

/** Replays HKS1 occupancy as a proxy for solid render blocks. HKS has no material or world coordinates. */
public final class FloodPreset implements BenchmarkPreset.WithInput {
    @Override public String id() { return "host-flood"; }

    @Override public Workload open(String variant, InputStream input) throws IOException {
        if (!variant.equals("default")) throw new IllegalArgumentException(variant);
        return new Flood(new DataInputStream(input));
    }

    private static final class Flood implements Workload {
        private final SectionFlood flood = new SectionFlood();
        private final int[] scratch = new int[256];
        private final int[][] chunks;
        private final long expected;

        Flood(DataInputStream data) throws IOException {
            int count = Hks.count(data);
            chunks = new int[count][];
            int[] queue = new int[4096];
            long hash = 1;
            int used = 0;
            for (int i = 0; i < count; i++) {
                BitSet mask = Hks.read(data);
                // The production builder bypasses both sparse and fully occluded sections.
                int occupied = mask.cardinality();
                if (occupied >= 256 && occupied < 4096) {
                    int[] rows = chunks[used++] = new int[256];
                    for (int bit=mask.nextSetBit(0); bit>=0; bit=mask.nextSetBit(bit+1)) {
                        rows[bit >>> 4] |= 1 << (bit & 15);
                    }
                    hash = hash*31 + Hks.reference(mask,queue);
                }
            }
            if (used == 0 || data.read() != -1) throw new IOException("No mixed sections or trailing bytes");
            expected = hash;
            System.out.println("HKS1 sections=" + count + " flood=" + used + " checksum=" + expected);
        }

        @Override public long execute() {
            long hash = 1;
            for (var chunk : chunks) {
                if (chunk == null) break;
                System.arraycopy(chunk,0,scratch,0,chunk.length);
                hash = hash*31 + flood.resolve(scratch);
            }
            return hash;
        }

        @Override public void validate(long result) {
            if (result != expected) throw new AssertionError("Connectivity checksum mismatch");
        }
    }
}
