package com.haikalat.host.bridge.command;

import com.haikalat.benchmark.api.BenchmarkPreset;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;

/** Replays the stock client's measured distance keys and verifies against its actual index buffer. */
public final class QuadReplayPreset implements BenchmarkPreset.WithInput {
    @Override public String id() { return "host-quad-replay"; }
    @Override public List<String> variants() { return List.of("merge", "radix", "reuse"); }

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
        return QuadOrderPreset.workload(distances, reference, variant.equals("merge"), variant.equals("reuse"));
    }
}
