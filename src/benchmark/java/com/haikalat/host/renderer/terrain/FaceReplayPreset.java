package com.haikalat.host.renderer.terrain;

import com.haikalat.benchmark.api.BenchmarkPreset;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

/** One compacted opaque section per operation. Uses original block positions from a stock JVM. */
public final class FaceReplayPreset implements BenchmarkPreset.WithInput {
    @Override public String id() { return "host-face-replay"; }
    @Override public List<String> variants() { return List.of("scalar", "packed", "reclassify"); }

    private record Mesh(ByteBuffer vertices, QuadFaces faces, byte[] directions) {}

    @Override public Workload open(String variant, InputStream input) throws IOException {
        if (!variants().contains(variant)) throw new IllegalArgumentException(variant);
        var in = new DataInputStream(input);
        if (in.readInt() != 0x48465131) throw new IOException("Expected HFQ1 block meshes");
        int count = in.readInt();
        if (count < 16 || count > 1024) throw new IOException("Invalid upload count");
        var meshes = new ArrayList<Mesh>();
        int total = 0;
        for (int m = 0; m < count; m++) {
            int n = in.readInt();
            if (n <= 0 || n > 65536 || n % 4 != 0 || (total += n * 32) > 24 << 20)
                throw new IOException("Invalid mesh " + m);
            byte[] data = new byte[n * 32];
            in.readFully(data);
            if (n < 256) continue;
            var source = ByteBuffer.allocateDirect(data.length).order(ByteOrder.LITTLE_ENDIAN).put(data).flip();
            var faces = QuadFaces.read(source, n);
            byte[] directions = new byte[n / 4];
            int eligible = 0;
            for (int i = 0; i < directions.length; i++) {
                directions[i] = direction(source, i * 128);
                if (directions[i] != 0) eligible++;
            }
            if ((eligible == 0) != (faces == null)) throw new IllegalStateException("Incorrect mask at mesh " + m);
            if (eligible != 0) meshes.add(new Mesh(source, faces, directions));
        }
        if (in.read() != -1 || meshes.isEmpty()) throw new IOException("Unexpected or empty mesh capture");
        return new Replay(meshes.toArray(Mesh[]::new), variant);
    }

    /** Independent rectangle test on the two signed edges leaving vertex zero. */
    private static byte direction(ByteBuffer b, int base) {
        int a = -1, bAxis = -1;
        float first = 0, second = 0;
        for (int axis = 0; axis < 3; axis++) {
            int p = base + axis * 4;
            float p0 = b.getFloat(p), p1 = b.getFloat(p + 32), p2 = b.getFloat(p + 64), p3 = b.getFloat(p + 96);
            if (!(p0 >= 0 && p0 <= 16 && p2 >= 0 && p2 <= 16)) return 0;
            if (p1 != p0) {
                if (a != -1 || p3 != p0 || p1 != p2 || Math.abs(p1 - p0) < .5f) return 0;
                a = axis;
                first = p1 - p0;
            } else if (p3 != p0) {
                if (bAxis != -1 || p3 != p2 || Math.abs(p3 - p0) < .5f) return 0;
                bAxis = axis;
                second = p3 - p0;
            } else if (p0 != p2) return 0;
        }
        if (a < 0 || bAxis < 0) return 0;
        int normal = 3 - a - bAxis;
        boolean positive = (first * second > 0) == ((a + 1) % 3 == bAxis);
        return (byte) (1 << (normal * 2 + (positive ? 1 : 0)));
    }

    private static final class Replay implements Workload {
        private static final int[] MASKS = {21, 22, 25, 26, 37, 38, 41, 42};
        private final Mesh[] meshes;
        private final ByteBuffer out = ByteBuffer.allocateDirect(65536 * 3).order(ByteOrder.LITTLE_ENDIAN);
        private final boolean scalar, reclassify;
        private int index, mask;
        private Mesh last;

        Replay(Mesh[] meshes, String variant) {
            this.meshes = meshes;
            scalar = variant.equals("scalar");
            reclassify = variant.equals("reclassify");
            for (int i = 0; i < meshes.length * MASKS.length; i++) validate(execute());
        }

        @Override public void reset() { index = 0; }

        @Override public long execute() {
            if (index == meshes.length * MASKS.length) index = 0;
            int i = index++;
            last = meshes[i % meshes.length];
            mask = MASKS[i / meshes.length];
            out.clear();
            if (scalar) {
                for (int q = 0; q < last.directions.length; q++) {
                    if ((last.directions[q] & mask) != 0) continue;
                    int v = q * 4;
                    out.putShort((short) v).putShort((short) (v + 1)).putShort((short) (v + 2))
                            .putShort((short) (v + 2)).putShort((short) (v + 3)).putShort((short) v);
                }
            } else {
                var faces = reclassify ? QuadFaces.read(last.vertices, last.directions.length * 4) : last.faces;
                faces.write(out, mask);
            }
            return out.position();
        }

        @Override public void validate(long bytes) {
            if (bytes != 12L * last.faces.remaining(mask)) throw new IllegalStateException("Invalid count");
            var in = out.flip().asShortBuffer();
            int[] order = {0, 1, 2, 2, 3, 0};
            for (int q = 0; q < last.directions.length; q++) {
                if ((last.directions[q] & mask) != 0) continue;
                for (int v : order) if (Short.toUnsignedInt(in.get()) != q * 4 + v)
                    throw new IllegalStateException("Changed face order at quad " + q);
            }
            if (in.hasRemaining()) throw new IllegalStateException("Trailing indices");
        }
    }
}
