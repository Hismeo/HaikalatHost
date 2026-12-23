package com.haikalat.host.bootstrap;

import java.util.List;
import java.util.function.Predicate;

//TODO CONFIG
public final class HostOptions {
    private static final List<String> RENDERERS = List.of("sodium", "embeddium", "rubidium", "iris", "oculus", "vulkanmod");

    public static final boolean ENABLED = Boolean.getBoolean("haikalathost.optimized");
    public static final boolean FULL_FRAME = Boolean.parseBoolean(System.getProperty("haikalathost.fullFrame", "true"));
    public static final boolean NVIDIA_SYNC_DEBUG = Boolean.parseBoolean(System.getProperty(
            "haikalathost.nvidiaSyncDebug", "true"));

    public static final boolean DEFERRED_WORLD = Boolean.parseBoolean(System.getProperty(
            "haikalathost.experimental.deferredWorld", "true"));
    public static final boolean DOUBLE_BUFFER = Boolean.getBoolean("haikalathost.experimental.doubleBuffer");
    public static final boolean STREAM_AHEAD = Boolean.getBoolean("haikalathost.experimental.streamAhead");
    public static final int TRACE_FRAMES = Math.clamp(Integer.getInteger("haikalathost.traceFrames", 0), 0, 32);
    public static final boolean COMPUTE = Boolean.getBoolean("haikalathost.gpuCull");
    public static final boolean GPU_FACES = Boolean.parseBoolean(System.getProperty(
            "haikalathost.experimental.gpuFaces", "true"));
    public static final boolean COMPACT_TERRAIN = Boolean.getBoolean("haikalathost.experimental.compactTerrain");
    public static final boolean TERRAIN_STAGING = Boolean.parseBoolean(System.getProperty(
            "haikalathost.experimental.terrainStaging", Boolean.toString(DOUBLE_BUFFER)));
    public static final boolean GPU_WEATHER = Boolean.getBoolean("haikalathost.experimental.gpuWeather");
    public static final boolean GPU_PARTICLES = Boolean.getBoolean("haikalathost.experimental.gpuParticles");
    public static final boolean GPU_MODELS = Boolean.parseBoolean(System.getProperty(
            "haikalathost.experimental.gpuModels", "true"));
    public static final boolean TERRAIN_STATS = Boolean.getBoolean("haikalathost.terrainStats");
    public static final boolean DIAGNOSTICS = Boolean.getBoolean("haikalathost.diagnostics");
    public static final boolean COVERAGE = Boolean.getBoolean("haikalathost.coverage");
    public static final int WORKERS = Math.clamp(Integer.getInteger("haikalathost.workers",
            Math.clamp(Runtime.getRuntime().availableProcessors() / 2, 2, 10)), 1, 32);

    public static String replacement(Predicate<String> loaded) {
        for (String mod : RENDERERS) if (loaded.test(mod)) return mod;
        return null;
    }

    private HostOptions() {}
}
