package com.haikalat.host.frontend.scene;

import net.minecraft.util.CubicSampler;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

/** Keep the game's 216 fetches, order and double precision. Only the accumulation is scalar. */
public final class BiomeColorSampler {
    private static final double[] KERNEL = {0, 1, 4, 6, 4, 1, 0};

    private BiomeColorSampler() {}

    public static Vec3 sample(Vec3 position, CubicSampler.Vec3Fetcher fetcher) {
        int x = Mth.floor(position.x), y = Mth.floor(position.y), z = Mth.floor(position.z);
        double dx = position.x - x, dy = position.y - y, dz = position.z - z;
        double sum = 0, r = 0, g = 0, b = 0;
        for (int i = 0; i < 6; i++) {
            double wx = Mth.lerp(dx, KERNEL[i + 1], KERNEL[i]);
            for (int j = 0; j < 6; j++) {
                double wxy = wx * Mth.lerp(dy, KERNEL[j + 1], KERNEL[j]);
                for (int k = 0; k < 6; k++) {
                    double weight = wxy * Mth.lerp(dz, KERNEL[k + 1], KERNEL[k]);
                    sum += weight;
                    Vec3 sample = fetcher.fetch(x - 2 + i, y - 2 + j, z - 2 + k);
                    if (sample.getClass() == Vec3.class) {
                        r += sample.x * weight;
                        g += sample.y * weight;
                        b += sample.z * weight;
                    } else {
                        // A modded fog implementation may return a specialized vector.
                        Vec3 scaled = sample.scale(weight);
                        r += scaled.x;
                        g += scaled.y;
                        b += scaled.z;
                    }
                }
            }
        }
        double scale = 1.0 / sum;
        return new Vec3(r * scale, g * scale, b * scale);
    }
}
