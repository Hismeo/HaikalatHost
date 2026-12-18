package com.haikalat.host.renderer.api.input;

/** Immutable configuration for a world. Frame tracing is opt-in and bounded. */
public record RenderOptions(Terrain terrain, boolean gpuModels, boolean gpuParticles, boolean gpuWeather,
                            Stream stream, boolean deferredWorld, int traceFrames) {
    public enum Stream { ORPHAN, DOUBLE, DOUBLE_TAIL }
    public record Terrain(int meshWorkers, boolean gpuCull, boolean gpuFaces, boolean compact, boolean staging) {
        public Terrain(int meshWorkers,boolean gpuCull,boolean gpuFaces,boolean compact) {
            this(meshWorkers,gpuCull,gpuFaces,compact,false);
        }
        public Terrain { meshWorkers = Math.clamp(meshWorkers, 1, 32); }
    }
    public RenderOptions(Terrain terrain, boolean gpuModels, Stream stream, boolean deferredWorld, int traceFrames) {
        this(terrain, gpuModels, false, false, stream, deferredWorld, traceFrames);
    }

    public RenderOptions {
        java.util.Objects.requireNonNull(terrain);
        java.util.Objects.requireNonNull(stream);
        traceFrames = Math.clamp(traceFrames, 0, 32);
    }
}
