package com.haikalat.host.renderer.particle;

import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.SplittableRandom;

import static org.junit.jupiter.api.Assertions.assertEquals;

class BillboardCornersTest {
    @Test
    void mutableQuaternionAndAlternatingRollMatchFourIndependentRotations() {
        var pose = new Quaternionf();
        var corners = new BillboardCorners();
        var random = new SplittableRandom(1801);
        for (int n = 0; n < 256; n++) {
            if (n == 1) pose.x = -0.0f;
            if (n > 1 && n % 3 != 0) pose.rotationXYZ(random.nextFloat(), random.nextFloat(), random.nextFloat());
            corners.rotate(pose);
            float x = random.nextFloat(-12, 12), y = random.nextFloat(-6, 6), z = random.nextFloat(-96, 96);
            float size = random.nextFloat(0, 2);
            for (int i = 0; i < 4; i++) {
                var expected = new Vector3f(i < 2 ? 1 : -1, i == 0 || i == 3 ? -1 : 1, 0)
                        .rotate(pose).mul(size).add(x, y, z);
                assertEquals(expected, corners.vertex(i, size, x, y, z));
            }
        }
    }

    @Test
    void channelsUseTheOriginalByteCastsNotRoundingOrClamping() {
        for (float alpha : new float[]{-1.5f, 0, .5f, 1, 1.5f, Float.NaN}) {
            int channels = BillboardCorners.rgba(-.2f, .125f, 1.0625f, alpha);
            assertEquals((byte) (-.2f * 255), (byte) channels);
            assertEquals((byte) (.125f * 255), (byte) (channels >>> 8));
            assertEquals((byte) (1.0625f * 255), (byte) (channels >>> 16));
            assertEquals((byte) (alpha * 255), (byte) (channels >>> 24));
        }
    }
}
