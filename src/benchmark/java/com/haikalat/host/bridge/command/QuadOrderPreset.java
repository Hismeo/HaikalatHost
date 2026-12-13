package com.haikalat.host.bridge.command;

import com.haikalat.benchmark.api.BenchmarkPreset;

import java.util.Arrays;
import java.util.List;
import java.util.SplittableRandom;
import java.util.stream.IntStream;

/** Same size as the 64-stand mixed scene; synthetic clustered distances with stable ties. */
public final class QuadOrderPreset implements BenchmarkPreset {
    @Override public String id() { return "host-quad-order"; }
    @Override public List<String> variants() { return List.of("merge", "radix"); }

    @Override public Workload open(String variant) {
        boolean radix = switch (variant) {
            case "merge" -> false;
            case "radix" -> true;
            default -> throw new IllegalArgumentException(variant);
        };
        float[] values = new float[2816];
        var random = new SplittableRandom(42);
        for (int i = 0; i < values.length; i++) {
            float depth = i < values.length / 2 ? 8.0F : 11.0F;
            values[i] = depth * depth + random.nextInt(512) / 32.0F;
        }
        var reference = IntStream.range(0, values.length).boxed()
                .sorted((a, b) -> Float.compare(values[b], values[a])).mapToInt(Integer::intValue).toArray();
        return new Workload() {
            private final QuadPermutation permutation = new QuadPermutation();
            private final int[] order = new int[values.length];

            @Override public long execute() {
                if (radix) permutation.sort(values, order);
                else permutation.merge(values, order);
                return order[order.length / 2];
            }

            @Override public void validate(long result) {
                if (!Arrays.equals(order, reference) || result != reference[reference.length / 2]) {
                    throw new IllegalStateException("Incorrect immediate quad order");
                }
            }
        };
    }
}
