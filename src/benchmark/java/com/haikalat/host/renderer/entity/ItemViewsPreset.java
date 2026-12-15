package com.haikalat.host.renderer.entity;

import com.haikalat.benchmark.api.BenchmarkPreset;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.Arrays;
import java.util.List;
import java.util.SplittableRandom;

/** BLOCK staging and tint math only. The game harness verifies actual NeoForge hooks and output bytes. */
public final class ItemViewsPreset implements BenchmarkPreset {
    @Override public String id() { return "host-item-views"; }
    @Override public List<String> variants() { return List.of("vertex", "quad", "tinted-vertex", "tinted-quad"); }
    @Override public Workload open(String variant) {
        if (!variants().contains(variant)) throw new IllegalArgumentException(variant);
        return new Batch(variant.endsWith("quad"), variant.startsWith("tinted-"));
    }

    private static final class Batch implements Workload {
        private final int[][] quads = new int[75][32];
        private final float[][] tints = new float[64][4];
        private final int[] output = new int[quads.length * tints.length * 4], expected;
        private final ByteBuffer record = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder());
        private final IntBuffer words = record.asIntBuffer();
        private final ItemVertexViews views = new ItemVertexViews();
        private final boolean bulk;

        Batch(boolean bulk, boolean tinted) {
            this.bulk = bulk;
            if (ByteOrder.nativeOrder() != ByteOrder.LITTLE_ENDIAN) throw new UnsupportedOperationException("Packed RGBA");
            var rng = new SplittableRandom(9731);
            for (int[] data : quads) {
                for (int i = 0; i < data.length; i++) data[i] = rng.nextInt();
                if (!tinted) for (int i = 3; i < data.length; i += 8) data[i] = -1;
            }
            for (float[] tint : tints) for (int i = 0; i < tint.length; i++) tint[i] = rng.nextFloat();
            expand(false);
            expected = output.clone();
        }

        @Override public void reset() { Arrays.fill(output, 0); }
        @Override public long execute() {
            expand(bulk);
            return output[output.length - 1];
        }

        private void expand(boolean packed) {
            int at = 0;
            for (float[] tint : tints) {
                float red = tint[0], green = tint[1], blue = tint[2], alpha = tint[3];
                for (int[] data : quads) {
                    if (packed) views.load(data);
                    int white = packed ? ItemVertexViews.tint(-1, red, green, blue, alpha) : 0;
                    for (int i = 0; i < 4; i++) {
                        ByteBuffer b;
                        int color;
                        if (packed) {
                            b = views.record(i);
                            int rgba = b.getInt(12);
                            color = rgba == -1 ? white : ItemVertexViews.tint(rgba, red, green, blue, alpha);
                        } else {
                            b = record.clear().order(ByteOrder.nativeOrder());
                            words.put(0, data, i * 8, 8);
                            color = (int) ((alpha * (b.get(15) & 255) / 255f) * 255f) << 24
                                    | (int) ((b.get(12) & 255) * red) << 16
                                    | (int) ((b.get(13) & 255) * green) << 8 | (int) ((b.get(14) & 255) * blue);
                        }
                        output[at++] = color ^ b.getInt(0) ^ b.getInt(4) ^ b.getInt(8) ^ b.getInt(16)
                                ^ b.getInt(20) ^ b.getInt(24) ^ b.getInt(28);
                    }
                }
            }
        }

        @Override public void validate(long result) {
            if (!Arrays.equals(expected, output)) throw new IllegalStateException("Different staged item data or tint");
        }
    }
}
