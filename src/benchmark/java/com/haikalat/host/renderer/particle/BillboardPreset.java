package com.haikalat.host.renderer.particle;

import com.haikalat.benchmark.api.BenchmarkPreset;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.Arrays;
import java.util.List;
import java.util.SplittableRandom;

/** Position expansion for a camera-facing batch or individually rolled billboards. No uploads or lighting. */
public final class BillboardPreset implements BenchmarkPreset {
    @Override public String id() { return "host-billboards"; }
    @Override public List<String> variants() { return List.of("stock", "cached", "roll-stock", "roll-cached"); }
    @Override public Workload open(String variant) {
        if (!variants().contains(variant)) throw new IllegalArgumentException(variant);
        return new Batch(variant.endsWith("cached"), variant.startsWith("roll-"));
    }

    private static final class Batch implements Workload {
        private static final int SIZE = 864;
        private final float[] input = new float[SIZE * 4], output = new float[SIZE * 12];
        private final Quaternionf[] poses = new Quaternionf[SIZE];
        private final BillboardCorners corners = new BillboardCorners();
        private final boolean cached;
        private final float[] expected;

        Batch(boolean cached, boolean roll) {
            this.cached = cached;
            var random = new SplittableRandom(17);
            var camera = new Quaternionf();
            for (int i = 0; i < SIZE; i++) {
                if (i % 144 == 0) camera.rotationYXZ(random.nextFloat(), random.nextFloat(), 0);
                poses[i] = new Quaternionf(camera);
                if (roll) poses[i].rotateZ(random.nextFloat() * 6);
                for (int j = 0; j < 3; j++) input[i * 4 + j] = random.nextFloat(-40, 40);
                input[i * 4 + 3] = random.nextFloat(.01f, 1);
            }
            expand(false);
            expected = output.clone();
        }

        @Override public void reset() { Arrays.fill(output, Float.NaN); }
        @Override public long execute() {
            expand(cached);
            return Float.floatToRawIntBits(output[output.length - 1]);
        }

        private void expand(boolean reuse) {
            int at = 0;
            for (int i = 0; i < SIZE; i++) {
                float x = input[i * 4], y = input[i * 4 + 1], z = input[i * 4 + 2], size = input[i * 4 + 3];
                var q = poses[i];
                if (reuse) corners.rotate(q);
                for (int k = 0; k < 4; k++) {
                    Vector3f v = reuse ? corners.vertex(k, size, x, y, z)
                            : new Vector3f(k < 2 ? 1 : -1, k == 0 || k == 3 ? -1 : 1, 0)
                            .rotate(q).mul(size).add(x, y, z);
                    output[at++] = v.x;
                    output[at++] = v.y;
                    output[at++] = v.z;
                }
            }
        }

        @Override public void validate(long result) {
            if (!Arrays.equals(expected, output)) throw new IllegalStateException("Different billboard positions");
        }
    }
}
