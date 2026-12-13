package com.haikalat.host.frontend.scene;

import net.minecraft.util.CubicSampler;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;

import static org.junit.jupiter.api.Assertions.assertEquals;

class BiomeColorSamplerTest {
    @Test
    void preservesEveryFetchAndTheExactVanillaResult() {
        var random = new SplittableRandom(42);
        for (int i = 0; i < 64; i++) {
            var position = switch (i) {
                case 0 -> Vec3.ZERO;
                case 1 -> new Vec3(-0.001, -128.5, 1.0);
                case 2 -> new Vec3(-30_000_000.125, 319.99, 29_999_999.75);
                default -> new Vec3(random.nextDouble(-1e6, 1e6), random.nextDouble(-128, 512),
                        random.nextDouble(-1e6, 1e6));
            };
            var vanilla = new Fetcher();
            var host = new Fetcher();
            Vec3 expected = CubicSampler.gaussianSampleVec3(position, vanilla);
            Vec3 actual = BiomeColorSampler.sample(position, host);
            assertEquals(216, vanilla.calls.size());
            assertEquals(vanilla.calls, host.calls);
            assertEquals(Double.doubleToRawLongBits(expected.x), Double.doubleToRawLongBits(actual.x));
            assertEquals(Double.doubleToRawLongBits(expected.y), Double.doubleToRawLongBits(actual.y));
            assertEquals(Double.doubleToRawLongBits(expected.z), Double.doubleToRawLongBits(actual.z));
        }
    }

    private static final class Fetcher implements CubicSampler.Vec3Fetcher {
        private final List<Vec3> calls = new ArrayList<>();

        @Override
        public Vec3 fetch(int x, int y, int z) {
            calls.add(new Vec3(x, y, z));
            if ((calls.size() & 7) == 0) {
                return new Vec3(x, y, z) {
                    @Override public Vec3 scale(double weight) { return super.scale(-weight); }
                };
            }
            return new Vec3(x * 0.17, y * 0.19, z * 0.31);
        }
    }
}
