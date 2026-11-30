package com.haikalat.host.client;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Opt-in render-thread CPU timings. Samples stay in memory until explicitly exported. */
public final class HandoffMetrics {
    public static final boolean ENABLED = Boolean.getBoolean("haikalathost.profileHandoff");
    private static final int MAX_SAMPLES = 1_000_000;
    private static final List<Sample> SAMPLES = ENABLED ? new ArrayList<>() : null;
    private static long frame;
    private static String scene = "startup";
    private static long dropped;

    enum Phase {
        FLUSH, TARGET_CAPTURE, STATE_CAPTURE, PRIOR_DRAIN, LEGACY_CALLBACK,
        BATCH_RESUME, LATE_DRAIN, STATE_RESTORE, HOST_STAGE
    }

    private HandoffMetrics() {}

    /** Called at a frame boundary by the profiling harness. */
    public static void frame(long number, String label) {
        if (!ENABLED) return;
        frame = number;
        scene = label;
    }

    static Sample begin(RenderStage stage) {
        return ENABLED ? new Sample(stage) : null;
    }

    static void mark(Sample sample, Phase phase) {
        if (sample == null) return;
        long now = System.nanoTime();
        sample.nanos[phase.ordinal()] += now - sample.last;
        sample.last = now;
    }

    static void finish(Sample sample, boolean completed) {
        if (sample == null) return;
        sample.total = System.nanoTime() - sample.start;
        sample.completed = completed;
        if (SAMPLES.size() < MAX_SAMPLES) SAMPLES.add(sample);
        else dropped++;
    }

    /** Export after sampling has stopped on the render thread. All durations are CPU wall nanoseconds. */
    public static void write(Path path) throws IOException {
        if (!ENABLED) return;
        Files.createDirectories(path.toAbsolutePath().getParent());
        try (BufferedWriter out = Files.newBufferedWriter(path)) {
            out.write("frame,scene,stage,completed,total_ns");
            for (Phase phase : Phase.values()) out.write("," + phase.name().toLowerCase(java.util.Locale.ROOT) + "_ns");
            out.newLine();
            for (Sample sample : SAMPLES) {
                out.write(sample.frame + "," + sample.scene + "," + sample.stage + "," + sample.completed + "," + sample.total);
                for (long duration : sample.nanos) out.write("," + duration);
                out.newLine();
            }
        }
        Files.writeString(path.resolveSibling("handoff-metrics.txt"),
                "clock=System.nanoTime\nunit=CPU wall nanoseconds\ndropped=" + dropped
                + "\nmax_samples=" + MAX_SAMPLES
                + "\nSampling includes timer calls and array writes. GPU execution is not measured.\n"
                + "Batch drain columns include rendering performed by endBatch.\n");
    }

    static final class Sample {
        final long frame = HandoffMetrics.frame;
        final String scene = HandoffMetrics.scene;
        final String stage;
        final long[] nanos = new long[Phase.values().length];
        final long start = System.nanoTime();
        long last = start;
        long total;
        boolean completed;

        Sample(RenderStage stage) {
            this.stage = stage == RenderStage.HUD ? "HUD"
                    : stage == RenderStage.AFTER_PARTICLES ? "AFTER_PARTICLES" : "CUSTOM";
        }
    }
}
