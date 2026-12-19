package com.haikalat.host.renderer.external;

import com.haikalat.host.renderer.api.event.StageHooks;
import com.haikalat.host.renderer.api.interop.ExternalDraw;
import com.haikalat.host.renderer.diagnostics.Counters;
import com.haikalat.host.renderer.graph.WorldGraph;
import com.haikalat.host.renderer.runtime.FrameCoordinator;
import com.kaleblangley.haikalat.core.command.CommandBuffer;
import com.kaleblangley.haikalat.core.device.GlRenderDevice;

/** A listener may request real GL once, then execute many operations against it. */
public final class ExternalGateway implements ExternalDraw, ExternalBarrier {
    private final FrameCoordinator frames;
    private final WorldGraph graph;
    private final Counters counters;
    private final GlRenderDevice device = new GlRenderDevice();
    private final CommandBuffer translated = device.createCommandBuffer();
    private boolean inEvent, real;

    public ExternalGateway(FrameCoordinator frames, WorldGraph graph, Counters counters) {
        this.frames = frames;
        this.graph = graph;
        this.counters = counters;
    }

    public void event(StageHooks hooks, StageHooks.Stage stage) {
        if (inEvent) throw new IllegalStateException("Nested stage");
        frames.checkView();
        counters.callbacks++;
        inEvent = true;
        real = false;
        long previous = counters.submitted;
        try {
            hooks.event(stage, this);
            finish();
        } finally {
            counters.trace.event(stage.name(), real, previous != counters.submitted);
            inEvent = false;
            translated.reset();
        }
        returned();
    }

    @Override public void beforeRealGl() {
        if (!inEvent) throw new IllegalStateException("Expired external scope");
        if (!real) {
            if (graph.pending()) counters.handoffs++;
            graph.submit();
            real = true;
        }
        flushTranslated();
    }

    @Override public boolean recordArrays(int mode, int first, int count) {
        if (!inEvent || first < 0 || count < 0) return false;
        // The call site verified that the program, vertex store, FBO and raster state stay
        // unchanged until finish() or the next physical state change.
        if (!real) beforeRealGl();
        translated.drawArrays(mode, first, count);
        counters.translated++;
        return true;
    }

    private void flushTranslated() {
        if (translated.commandCount() == 0) return;
        device.invalidateState();
        try {
            device.execute(translated);
        } finally {
            translated.reset();
            device.invalidateState();
        }
    }

    @Override public void finish() {
        if (inEvent) flushTranslated();
    }

    @Override public void beforeObject() {
        graph.submit();
        counters.externalDraws++;
    }

    @Override public void returned() { frames.revalidate(graph.bound()); }
}
