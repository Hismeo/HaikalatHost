package com.haikalat.benchmark.snapshot;

record BenchmarkConfig(int width, int height, int sections, int quadsPerSide, int warmup, int warmupMs, int frames, int rounds, int batch) {
    static BenchmarkConfig read() {
        int frames = property("frames", 200, 1, 2000);
        return new BenchmarkConfig(
                property("width", 640, 64, 3840),
                property("height", 360, 64, 2160),
                property("sections", 512, 1, 2048),
                property("quadsPerSide", 4, 1, 8),
                property("warmup", 120, 1, 20_000),
                property("warmupMs", 2000, 0, 60_000),
                frames,
                property("rounds", 4, 1, 20),
                Math.min(frames, property("batch", 16, 1, 64)));
    }

    int quadsPerSection() {
        return quadsPerSide * quadsPerSide;
    }

    int trianglesPerFrame() {
        return sections * quadsPerSection() * 2;
    }

    private static int property(String name, int fallback, int min, int max) {
        String key = "snapshotbench." + name;
        int value = Integer.parseInt(System.getProperty(key, Integer.toString(fallback)));
        if (value < min || value > max) {
            throw new IllegalArgumentException(key + " must be between " + min + " and " + max);
        }
        return value;
    }
}
