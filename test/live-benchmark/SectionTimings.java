package com.haikalat.check.performance;

import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.chunk.SectionCompiler;

import java.util.Arrays;
import java.util.Properties;

/** Optional movement diagnostic. Collect complete calls only, without retaining sections or meshes. */
public final class SectionTimings {
    private static final ThreadLocal<Span> REGIONS = ThreadLocal.withInitial(Span::new);
    private static final ThreadLocal<Span> BUILDS = ThreadLocal.withInitial(Span::new);
    private static volatile SectionTimings active;
    private final Samples empty = new Samples(), region = new Samples(), compile = new Samples();
    private final Samples blocks = new Samples(), finalizeLayers = new Samples(), visibility = new Samples();
    private long solidMeshes, solidBytes;

    private static final class Span {
        SectionTimings owner;
        long start, afterBlocks, beforeResolve;

        void begin() {
            if (owner != null) throw new IllegalStateException("Reentrant section diagnostic");
            owner = active;
            afterBlocks = beforeResolve = 0;
            start = System.nanoTime();
        }
    }

    private static final class Samples {
        private final long[] values = new long[131072];
        private int count;
        private long total;

        void record(long ns) {
            if (ns < 0 || count == values.length) throw new IllegalStateException("Invalid section timing or overflow");
            values[count++] = ns;
            total += ns;
        }

        void save(Properties info, String stage) {
            String key = "section." + stage + ".";
            info.setProperty(key + "count", Integer.toString(count));
            info.setProperty(key + "total_ns", Long.toString(total));
            if (count == 0) return;
            Arrays.sort(values, 0, count);
            for (int p : new int[]{50, 95, 99})
                info.setProperty(key + "p" + p + "_ns", Long.toString(values[(count * p - 1) / 100]));
        }
    }

    public static void beginRegion() { REGIONS.get().begin(); }
    public static void beginBuild() { BUILDS.get().begin(); }
    public static void afterBlocks() { BUILDS.get().afterBlocks = System.nanoTime(); }
    public static void beforeResolve() { BUILDS.get().beforeResolve = System.nanoTime(); }

    public static void endRegion(boolean skipped) {
        long end = System.nanoTime();
        Span span = REGIONS.get();
        var target = span.owner;
        span.owner = null;
        if (target == null) return;
        synchronized (target) {
            if (target == active) (skipped ? target.empty : target.region).record(end - span.start);
        }
    }

    public static void endBuild(SectionCompiler.Results result) {
        long end = System.nanoTime();
        Span span = BUILDS.get();
        var target = span.owner;
        span.owner = null;
        if (target == null) return;
        var solid = result.renderedLayers.get(RenderType.solid());
        synchronized (target) {
            if (target != active) return;
            target.compile.record(end - span.start);
            target.blocks.record(span.afterBlocks - span.start);
            target.finalizeLayers.record(span.beforeResolve - span.afterBlocks);
            target.visibility.record(end - span.beforeResolve);
            if (solid != null) {
                target.solidMeshes++;
                target.solidBytes += solid.vertexBuffer().remaining();
            }
        }
    }

    static void start() { active = new SectionTimings(); }

    static void stop(Properties info) {
        var target = active;
        synchronized (target) {
            active = null;
            target.empty.save(info, "empty");
            target.region.save(info, "region");
            target.compile.save(info, "compile");
            target.blocks.save(info, "blocks");
            target.finalizeLayers.save(info, "finalize_layers");
            target.visibility.save(info, "visibility");
            info.setProperty("section.solid_meshes", Long.toString(target.solidMeshes));
            info.setProperty("section.solid_vertex_bytes", Long.toString(target.solidBytes));
        }
    }
}
