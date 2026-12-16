package com.haikalat.host.bridge.command;

import com.haikalat.benchmark.api.BenchmarkPreset;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;

/** Replays the stock client's measured distance keys and verifies against its actual index buffer. */
public final class QuadReplayPreset implements BenchmarkPreset.WithInput {
    @Override public String id() { return "host-quad-replay"; }
    @Override public List<String> variants() {
        return List.of("merge", "radix", "reuse", "shorts", "packed", "copy");
    }

    @Override public Workload open(String variant, InputStream input) throws IOException {
        if (!variants().contains(variant)) throw new IllegalArgumentException(variant);
        var data = new DataInputStream(input);
        if (data.readInt() != 0x48514F31) throw new IOException("Expected HQO1 immediate order capture");
        int size = data.readInt();
        if (size < 1024 || size > 16_384) throw new IOException("Unsupported quad count " + size);
        float[][] distances = new float[64][size];
        int[][] reference = new int[64][size];
        for (int f = 0; f < distances.length; f++) {
            for (int i = 0; i < size; i++) distances[f][i] = data.readFloat();
            for (int i = 0; i < size; i++) reference[f][i] = data.readUnsignedShort();
        }
        if (data.read() != -1) throw new IOException("Trailing data in immediate order capture");
        if (variant.equals("shorts") || variant.equals("packed") || variant.equals("copy")) {
            return new Indices(distances, reference, variant);
        }
        return QuadOrderPreset.workload(distances, reference, variant.equals("merge"), variant.equals("reuse"));
    }

    /** Include order validation in every variant. Only the index expansion strategy changes. */
    private static final class Indices implements Workload {
        private final QuadPermutation sorter = new QuadPermutation();
        private final float[][] inputs;
        private final int[][] reference;
        private final int[] order;
        private final ByteBuffer output, cached;
        private final boolean packed;
        private int frame;

        Indices(float[][] inputs, int[][] reference, String mode) {
            this.inputs = inputs;
            this.reference = reference;
            order = new int[inputs[0].length];
            output = ByteBuffer.allocateDirect(order.length * QuadIndices.BYTES).order(ByteOrder.LITTLE_ENDIAN);
            packed = mode.equals("packed");
            cached = mode.equals("copy") ? ByteBuffer.allocate(output.capacity()).order(output.order()) : null;
            for (int i = 0; i < inputs.length; i++) validate(execute());
        }

        @Override public void reset() { frame = 0; }

        @Override public long execute() {
            if (frame == inputs.length) frame = 0;
            var distances = inputs[frame++];
            if (!QuadPermutation.stillOrdered(distances, order)) {
                sorter.sort(distances, order);
                if (cached != null) QuadIndices.write(cached, order);
            }
            if (cached != null) {
                output.put(0, cached, 0, cached.capacity());
            } else if (packed) {
                QuadIndices.write(output, order);
            } else {
                int at = 0;
                for (int quad : order) {
                    int base = quad * 4;
                    output.putShort(at, (short) base);
                    output.putShort(at + 2, (short) (base + 1));
                    output.putShort(at + 4, (short) (base + 2));
                    output.putShort(at + 6, (short) (base + 2));
                    output.putShort(at + 8, (short) (base + 3));
                    output.putShort(at + 10, (short) base);
                    at += QuadIndices.BYTES;
                }
            }
            return output.getInt(output.capacity() - 4);
        }

        @Override public void validate(long result) {
            int[] triangle = {0, 1, 2, 2, 3, 0};
            int at = 0;
            for (int quad : reference[frame - 1]) {
                for (int index : triangle) {
                    if (Short.toUnsignedInt(output.getShort(at)) != quad * 4 + index)
                        throw new IllegalStateException("Wrong index in captured frame " + frame + " at byte " + at);
                    at += 2;
                }
            }
            if (result != output.getInt(at - 4)) throw new IllegalStateException("Wrong tail");
        }
    }
}
