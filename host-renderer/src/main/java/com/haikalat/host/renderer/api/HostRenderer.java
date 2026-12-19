package com.haikalat.host.renderer.api;

import com.haikalat.host.renderer.api.event.StageHooks;
import com.haikalat.host.renderer.api.frame.FrameCollector;
import com.haikalat.host.renderer.api.frame.FrameData.Tick;
import com.haikalat.host.renderer.api.frame.FrameDrawer;
import com.haikalat.host.renderer.api.input.RenderOptions;
import com.haikalat.host.renderer.api.input.SectionInput;
import com.haikalat.host.renderer.api.input.WorldInput;
import com.haikalat.host.renderer.api.input.WorldSources;
import com.haikalat.host.renderer.api.interop.Targets;
import com.haikalat.host.renderer.api.output.RenderStats;
import com.haikalat.host.renderer.api.output.SectionView;
import com.haikalat.host.renderer.api.output.TerrainStorage;
import com.haikalat.host.renderer.diagnostics.Counters;
import com.haikalat.host.renderer.frame.FrameLayout;
import com.haikalat.host.renderer.runtime.FrameCoordinator;
import com.haikalat.host.renderer.world.WorldRenderer;
import com.kaleblangley.haikalat.backend.GlCapabilityContract;

import java.util.function.Consumer;
import java.util.function.LongConsumer;

/** Single-view entry. Returning false means no frame work was started. Exceptions never authorize replay. */
public final class HostRenderer implements AutoCloseable {
    /** One per client, also active when no world is installed. */
    public static final class Frames implements AutoCloseable {
        private final FrameLayout layout = new FrameLayout();

        public boolean render(Tick tick, FrameCollector input, FrameDrawer output) {
            return layout.render(tick, input, output);
        }

        @Override public void close() { layout.close(); }
    }

    private final FrameCoordinator frames = new FrameCoordinator();
    private final Counters stats;
    private final RenderOptions options;
    private WorldRenderer world;
    private boolean closed, resetAfterFrame, closeAfterFrame;

    public HostRenderer(int workers, boolean compute) {
        this(new RenderOptions(new RenderOptions.Terrain(workers, compute, false, false),
                false, RenderOptions.Stream.ORPHAN, false, 0));
    }

    public HostRenderer(RenderOptions options) {
        this.options = options;
        this.stats = new Counters(options.traceFrames());
    }

    public static boolean supported() { return GlCapabilityContract.inspectCurrent().meetsRequirements(); }
    public boolean active() { return frames.active(); }
    public long generation() { return frames.generation(); }

    public boolean render(WorldInput input, WorldSources sources, Targets targets, StageHooks hooks) {
        if (closed || input.generation() != generation() || !frames.begin(targets)) return false;
        try {
            stats.begin();
            if (world == null) world = new WorldRenderer(frames, stats, options);
            world.render(input, sources, targets, hooks);
            return true;
        } finally {
            frames.end();
            if (closeAfterFrame) close();
            else if (resetAfterFrame) reload();
        }
    }

    public void sectionChanged(SectionInput.Change change, int x, int y, int z) {
        frames.checkThread();
        if (world != null) world.terrain().collector().change(change, x, y, z);
    }

    public boolean compiled(int x, int y, int z) { return world != null && world.terrain().compiled(x, y, z); }
    public boolean visible(int x, int y, int z) { return world != null && world.terrain().visible(x, y, z); }
    public boolean ready() { return world != null && world.terrain().drained(); }
    public long sectionSignature() { return world == null ? 0 : world.terrain().signature(); }
    public long indexUpdates() { return stats.indexUpdates; }
    /** Index rewrites of the resident section, excluding its initial mesh upload. */
    public long indexUpdates(int sx, int sy, int sz) {
        frames.checkThread();
        return world == null ? -1 : world.terrain().indexUpdates(sx, sy, sz);
    }
    public int readyToUpload() { return world == null ? 0 : world.terrain().readyToUpload(); }
    public int idleWorkers() { return world == null ? 0 : world.terrain().idleWorkers(); }
    public void inspect(Consumer<SectionView> sink) {
        frames.checkThread();
        if (world != null) world.terrain().inspect(sink);
    }

    /** Reusable trace buffers. Returns row count, or negative required capacity without writing.
     * Origins use Cell.block coordinates. Zero publication means uncompiled. Flags are defined by SectionView. */
    public int copySections(long[] origins, long[] publications, byte[] flags) {
        frames.checkThread();
        return world == null ? 0 : world.terrain().copySections(origins, publications, flags);
    }

    /** A diagnostic interval never resets the lifetime counters or touches the render scheduler. */
    public void markSectionTimings() {
        frames.checkThread();
        stats.markSectionTimings();
    }

    /** Optional boundary inside the current timing interval, e.g. a reversal of movement. */
    public void stampSectionTimings() {
        frames.checkThread();
        stats.stampSections();
    }

    public String sectionTimings() {
        frames.checkThread();
        return stats.sectionTimings();
    }

    public void blockEntities(LongConsumer consumer) {
        if (world == null) return;
        world.terrain().localEntities(consumer);
        world.terrain().globalEntities(consumer);
    }

    public RenderStats stats() { return world == null ? RenderStats.EMPTY : world.terrain().stats(); }
    public String diagnostics() { return stats.summary(); }
    public String frameTrace() { return stats.trace.report(); }

    public TerrainStorage storage() {
        frames.checkThread();
        if (world != null) return world.terrain().storage();
        return new TerrainStorage(0, 0, 0, 0, stats.vertexUploads, stats.indexUploads,
                stats.vertexWrites, stats.indexWrites, stats.fenceIssued, stats.fenceComplete, 0,
                stats.indexedDraws, stats.drawGroups, stats.submitted, stats.callbacks, stats.handoffs);
    }

    public void reload() {
        if (closed) return;
        if (active()) { resetAfterFrame = true; return; }
        frames.invalidate();
        resetAfterFrame = false;
        if (world != null) {
            var old = world;
            world = null;
            old.close();
        }
    }

    @Override public void close() {
        if (closed) return;
        if (active()) { closeAfterFrame = true; return; }
        reload();
        frames.close();
        closed = true;
    }
}
