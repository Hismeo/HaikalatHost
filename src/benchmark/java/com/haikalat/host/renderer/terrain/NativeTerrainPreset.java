package com.haikalat.host.renderer.terrain;

import com.haikalat.benchmark.api.BenchmarkPreset;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.List;

/** HKS v1 occupancy, one monochrome cube section per operation. No game, renderer or GL classes. */
public final class NativeTerrainPreset implements BenchmarkPreset.WithInput {
    @Override public String id() { return "host-native-terrain"; }
    @Override public List<String> variants() { return List.of("staged", "direct"); }

    @Override public Workload open(String variant, InputStream input) throws IOException {
        if (!variants().contains(variant)) throw new IllegalArgumentException(variant);
        var data = new DataInputStream(input);
        if (data.readInt() != 0x484B5301) throw new IOException("Expected HKS v1 occupancy");
        int count = data.readInt();
        if (count < 1 || count > 1_000_000) throw new IOException("Invalid HKS section count");
        // Fixed-size, evenly spaced sample. Consume the whole stream for the runner's digest.
        short[][] sections = new short[Math.min(256, count)][256];
        int read = 0;
        byte[] discarded = new byte[512];
        for (int i = 0; i < sections.length; i++) {
            int pick = (int) ((2L * i + 1) * count / (2 * sections.length));
            while (read < pick) {
                data.readFully(discarded);
                read++;
            }
            for (int row = 0; row < 256; row++) sections[i][row] = data.readShort();
            read++;
        }
        while (read++ < count) data.readFully(discarded);
        if (data.read() != -1) throw new IOException("Trailing HKS data");
        return new Replay(sections, variant.equals("direct"));
    }

    private static final class Replay implements Workload {
        private static final short[] AIR = new short[96];
        private static final NativeSolidBuilder.Material STONE =
                new NativeSolidBuilder.Material(0xff918679, 0x00f000a0, .125f, .25f, .1875f, .3125f);
        private final short[][] sections;
        private final int[] quads;
        private final boolean direct;
        private final NativeSolidBuilder writer = new NativeSolidBuilder();
        private TerrainGeometry.Bounds bounds;
        private QuadFaces faces;
        private ByteBuffer output;
        private int index;

        Replay(short[][] sections, boolean direct) throws IOException {
            this.sections = sections;
            this.direct = direct;
            quads = new int[sections.length];
            var other = new NativeSolidBuilder();
            var checks = new MeshChecks();
            for (int i = 0; i < sections.length; i++) {
                // Count shared edges exactly once, independently of the builder's surface masks.
                short[] rows = sections[i];
                for (int r = 0; r < rows.length; r++) {
                    int row = Short.toUnsignedInt(rows[r]);
                    int pairs = Integer.bitCount(row & (row >>> 1));
                    if ((r & 15) != 0) pairs += Integer.bitCount(row & rows[r - 1]);
                    if (r >= 16) pairs += Integer.bitCount(row & rows[r - 16]);
                    quads[i] += Integer.bitCount(row) * 6 - pairs * 2;
                }
                if (quads[i] <= 0) throw new IOException("Empty HKS sample " + i);
                validate(execute());
                other.build(new NativeSolidBuilder.Snapshot(rows, AIR, STONE), !direct);
                if (output.mismatch(other.vertices()) != -1)
                    throw new IllegalStateException("Different BLOCK bytes at sample " + i);
                var nativeMesh = direct ? writer : other;
                checks.check(output, nativeMesh.bounds(), nativeMesh::faceMask, nativeMesh::count);
            }
        }

        @Override public void reset() { index = 0; }

        @Override public long execute() {
            if (index == sections.length) index = 0;
            writer.build(new NativeSolidBuilder.Snapshot(sections[index++], AIR, STONE), direct);
            output = writer.vertices();
            int vertices = writer.quads() * 4;
            bounds = direct ? writer.bounds() : TerrainGeometry.Bounds.read(output, vertices, 0);
            faces = direct ? null : QuadFaces.read(output, vertices);
            int west = direct ? writer.count(0) : writer.quads() - faces.remaining(1);
            return (long) writer.indexCount() << 32 | west;
        }

        @Override public void validate(long result) {
            int n = quads[index - 1];
            if (result >>> 32 != 6L * n || output.remaining() != 128 * n || bounds == null
                    || (int) result <= 0 || (int) result > n)
                throw new IllegalStateException("Invalid mesh at sample " + (index - 1));
        }
    }
}
