package com.haikalat.host.bridge.command;

import com.haikalat.benchmark.api.BenchmarkPreset;

import java.util.Arrays;
import java.util.List;
import java.util.SplittableRandom;
import java.util.stream.IntStream;

/** Same size as the 64-stand mixed scene; synthetic clustered distances with stable ties. */
public final class QuadOrderPreset implements BenchmarkPreset {
    @Override public String id() { return "host-quad-order"; }
    @Override public List<String> variants() {
        return List.of("merge", "radix", "moving", "moving-reuse", "shuffle", "shuffle-reuse", "descending");
    }

    @Override public Workload open(String variant) {
        if (!variants().contains(variant)) throw new IllegalArgumentException(variant);
        boolean reuse = variant.endsWith("-reuse");
        boolean moving = variant.startsWith("moving"), shuffle = variant.startsWith("shuffle");
        boolean merge = variant.equals("merge");
        // Each group of eight adjacent frames has moving keys and the same order. Shuffle
        // gives a new order every frame to expose the cost of a failed validation.
        int size = 2816, frames = moving || shuffle ? 32 : 1;
        float[][] values = new float[frames][size];
        int[][] reference = new int[frames][];
        var random = new SplittableRandom(42);
        for (int f = 0; f < frames; f++) {
            float[] current = values[f];
            for (int i = 0; i < size; i++) {
                float depth = i < size / 2 ? 8.0F : 11.0F;
                current[i] = variant.equals("descending") ? size - i : moving && f % 8 != 0
                        ? values[f - 1][i] + 0.125f : depth * depth + random.nextInt(512) / 32.0F;
            }
            reference[f] = IntStream.range(0, size).boxed().sorted((a, b) -> Float.compare(current[b], current[a]))
                    .mapToInt(Integer::intValue).toArray();
        }
        return workload(values, reference, merge, reuse);
    }

    static Workload workload(float[][] values, int[][] reference, boolean merge, boolean reuse) {
        int frames = values.length, size = values[0].length;
        if (Integer.bitCount(frames) != 1) throw new IllegalArgumentException("Expected power-of-two batch count");
        return new Workload() {
            private final QuadPermutation permutation = new QuadPermutation();
            private final int[] order = new int[size];
            private int frame;

            { for (int i = 0; i < frames; i++) validate(execute()); }

            @Override public void reset() { frame = 0; }

            @Override public long execute() {
                float[] current = values[frame++ & (frames - 1)];
                if (merge) permutation.merge(current, order);
                else if (!reuse || !QuadPermutation.stillOrdered(current, order)) permutation.sort(current, order);
                return order[order.length / 2];
            }

            @Override public void validate(long result) {
                int[] expected = reference[(frame - 1) & (frames - 1)];
                if (!Arrays.equals(order, expected) || result != expected[expected.length / 2]) {
                    throw new IllegalStateException("Incorrect immediate quad order");
                }
            }
        };
    }
}
