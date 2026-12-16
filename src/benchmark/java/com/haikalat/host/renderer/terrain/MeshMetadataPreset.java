package com.haikalat.host.renderer.terrain;

import com.haikalat.benchmark.api.BenchmarkPreset;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.Objects;

/** Cost of producing both bounds and face metadata from one already-baked HFQ1 BLOCK upload. */
public final class MeshMetadataPreset implements BenchmarkPreset.WithInput {
    @Override public String id() { return "host-mesh-metadata"; }
    @Override public List<String> variants() { return List.of("scans", "fused"); }

    @Override public Workload open(String variant, InputStream input) throws IOException {
        if (!variants().contains(variant)) throw new IllegalArgumentException(variant);
        var data = new DataInputStream(input);
        if (data.readInt() != 0x48465131) throw new IOException("Expected HFQ1 block meshes");
        int count = data.readInt();
        if (count < 1 || count > 1024) throw new IOException("Invalid upload count");
        var uploads = new ByteBuffer[count];
        int total = 0;
        for (int i = 0; i < count; i++) {
            int n = data.readInt();
            if (n <= 0 || n > QuadFaces.MAX_VERTICES || n % 4 != 0 || (total += n * 32) > 24 << 20)
                throw new IOException("Invalid mesh " + i);
            byte[] bytes = new byte[n * 32];
            data.readFully(bytes);
            uploads[i] = ByteBuffer.allocateDirect(bytes.length).order(ByteOrder.LITTLE_ENDIAN).put(bytes).flip();
        }
        if (data.read() != -1) throw new IOException("Trailing HFQ1 data");
        return new Replay(uploads, variant.equals("fused"));
    }

    private static final class Replay implements Workload {
        private final ByteBuffer[] uploads;
        private final boolean fused;
        private int index;
        private TerrainGeometry.Bounds bounds;
        private Fused single;
        private QuadFaces faces;

        Replay(ByteBuffer[] uploads, boolean fused) {
            this.uploads = uploads;
            this.fused = fused;
            var checks = new MeshChecks();
            for (ByteBuffer upload : uploads) {
                validate(execute());
                var next = fused ? single : new Fused(upload);
                checks.check(upload, next.bounds, q -> next.mask[q], side -> next.counts[side]);
            }
        }

        @Override public void reset() { index = 0; }

        @Override public long execute() {
            if (index == uploads.length) index = 0;
            ByteBuffer b = uploads[index++];
            if (fused) {
                single = new Fused(b);
                bounds = single.bounds;
                return single.counts[0];
            }
            int n = b.remaining() / 32;
            faces = QuadFaces.read(b, n);
            bounds = TerrainGeometry.Bounds.read(b, n, 0);
            return faces == null ? 0 : n / 4 - faces.remaining(1);
        }

        @Override public void validate(long west) {
            ByteBuffer b = uploads[index - 1];
            int n = b.remaining() / 32;
            QuadFaces expected = QuadFaces.read(b, n);
            if (!Objects.equals(bounds, TerrainGeometry.Bounds.read(b, n, 0))
                    || west != (expected == null ? 0 : n / 4 - expected.remaining(1)))
                throw new IllegalStateException("Invalid metadata at upload " + (index - 1));
        }
    }

    /** Alternative reader, intentionally benchmark-only. The packed normal is not a winding proof. */
    private static final class Fused {
        private final TerrainGeometry.Bounds bounds;
        private final byte[] mask;
        private final int[] counts = new int[6];

        Fused(ByteBuffer data) {
            mask = new byte[data.remaining() / 128];
            float minX = Float.POSITIVE_INFINITY, minY = minX, minZ = minX;
            float maxX = Float.NEGATIVE_INFINITY, maxY = maxX, maxZ = maxX;
            for (int q = 0, a = data.position(); q < mask.length; q++, a += 128) {
                float x0 = data.getFloat(a), y0 = data.getFloat(a + 4), z0 = data.getFloat(a + 8);
                float x1 = data.getFloat(a + 32), y1 = data.getFloat(a + 36), z1 = data.getFloat(a + 40);
                float x2 = data.getFloat(a + 64), y2 = data.getFloat(a + 68), z2 = data.getFloat(a + 72);
                float x3 = data.getFloat(a + 96), y3 = data.getFloat(a + 100), z3 = data.getFloat(a + 104);
                minX = Math.min(minX, Math.min(Math.min(x0, x1), Math.min(x2, x3)));
                minY = Math.min(minY, Math.min(Math.min(y0, y1), Math.min(y2, y3)));
                minZ = Math.min(minZ, Math.min(Math.min(z0, z1), Math.min(z2, z3)));
                maxX = Math.max(maxX, Math.max(Math.max(x0, x1), Math.max(x2, x3)));
                maxY = Math.max(maxY, Math.max(Math.max(y0, y1), Math.max(y2, y3)));
                maxZ = Math.max(maxZ, Math.max(Math.max(z0, z1), Math.max(z2, z3)));
                int x = edge(x0, x1, x2, x3), y = edge(y0, y1, y2, y3), z = edge(z0, z1, z2, z3);
                int side;
                if (x == 0 && (y | z) == 3)
                    side = (y1 - y0) * (z3 - z0) > (z1 - z0) * (y3 - y0) ? 1 : 0;
                else if (y == 0 && (z | x) == 3)
                    side = (z1 - z0) * (x3 - x0) > (x1 - x0) * (z3 - z0) ? 3 : 2;
                else if (z == 0 && (x | y) == 3)
                    side = (x1 - x0) * (y3 - y0) > (y1 - y0) * (x3 - x0) ? 5 : 4;
                else continue;
                mask[q] = (byte) (1 << side);
                counts[side]++;
            }
            bounds = Float.isFinite(minX) && Float.isFinite(minY) && Float.isFinite(minZ)
                    && Float.isFinite(maxX) && Float.isFinite(maxY) && Float.isFinite(maxZ)
                    ? new TerrainGeometry.Bounds(minX, minY, minZ, maxX, maxY, maxZ) : null;
        }

        // 0 constant, 1 changes on edge 0→1, 2 changes on edge 0→3, 4 unsupported.
        private static int edge(float a, float b, float c, float d) {
            if (!(a >= 0 && a <= 16 && c >= 0 && c <= 16)) return 4;
            if (a == c) return a == b && a == d ? 0 : 4;
            if (Math.abs(c - a) < .5f) return 4;
            if (a == d && b == c) return 1;
            return a == b && c == d ? 2 : 4;
        }
    }
}
