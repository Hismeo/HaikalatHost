package com.haikalat.host.renderer.terrain;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;

/** HBR1 preserves draw order, not upload events, vertex payloads or layer boundaries with mods. */
final class OpaqueTrace {
    record View(double x, double y, double z, Draw[][] layers) {}
    record Draw(int count, int block, int base, int x, int y, int z) {}

    static View[] read(InputStream input) throws IOException {
        var in = new DataInputStream(input);
        if (in.readInt() != 0x48425231) throw new IOException("Expected HBR1 virtual opaque draws");
        int steps = in.readInt(), total = 0;
        if (steps < 2 || steps > 512) throw new IOException("Invalid step count");
        var views = new View[steps];
        for (int step = 1; step <= steps; step++) {
            if (in.readInt() != step) throw new IOException("Out-of-order step " + step);
            double x = in.readDouble(), y = in.readDouble(), z = in.readDouble();
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) throw new IOException("Invalid camera");
            Draw[][] layers = new Draw[3][];
            for (int layer = 0; layer < 3; layer++) {
                var draws = new ArrayList<Draw>();
                int indices;
                while ((indices = in.readInt()) != 0) {
                    int block = in.readInt(), base = in.readInt();
                    if (block == -1) throw new IOException("Private VAO has no known mirror location. Use a fully virtual capture.");
                    if (block < 0 || block >= 64 || indices < 0 || indices > 393216 || indices % 6 != 0
                            || base < 0 || base > (512 << 20) / 32 - indices / 6 * 4
                            || draws.size() >= 4096 || ++total > 1_048_576)
                        throw new IOException("Invalid draw at step " + step);
                    draws.add(new Draw(indices, block, base, in.readInt(), in.readInt(), in.readInt()));
                }
                layers[layer] = draws.toArray(Draw[]::new);
            }
            views[step - 1] = new View(x, y, z, layers);
        }
        if (total < 1024 || in.read() != -1) throw new IOException("Insufficient or trailing draw data");
        return views;
    }
}
