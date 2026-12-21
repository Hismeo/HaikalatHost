package com.haikalat.host.minecraft.lifecycle;

import com.haikalat.host.bootstrap.HostOptions;
import com.haikalat.host.bootstrap.WorldRendererGuard;
import com.haikalat.host.diagnostics.DrawCoverage;
import com.haikalat.host.minecraft.access.HostLevel;
import com.haikalat.host.minecraft.blaze3d.ViewState;
import com.haikalat.host.renderer.api.HostRenderer;
import com.haikalat.host.renderer.api.frame.CpuFrames;
import com.haikalat.host.renderer.api.input.RenderOptions;
import com.haikalat.host.renderer.api.input.SectionInput.Change;
import com.haikalat.host.renderer.api.input.WorldInput;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.ItemBlockRenderTypes;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.RenderBuffers;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.joml.Matrix4f;

import java.util.function.Consumer;

/** Ownership is settled when a level is installed, before either renderer allocates its section state. */
public final class WorldRuntime implements AutoCloseable {
    private final DrawCoverage coverage = new DrawCoverage(HostOptions.COVERAGE);
    private final TerrainMonitor monitor = HostOptions.TERRAIN_STATS ? new TerrainMonitor() : null;
    private final NvidiaSubmission submission = new NvidiaSubmission();
    private final CpuFrames<WorldPage> pages = new CpuFrames<>(WorldPage::new);
    private final WorldView.Bindings[] bindings = new WorldView.Bindings[2];
    private final WorldInput[] pending = new WorldInput[2];
    private volatile HostRenderer engine;
    private volatile long epoch;
    private ClientLevel level;
    private WorldView view;
    private boolean loggedRecursiveView;

    private static RenderOptions renderOptions() {
        var terrain = new RenderOptions.Terrain(HostOptions.WORKERS, HostOptions.COMPUTE, HostOptions.GPU_FACES,
                HostOptions.COMPACT_TERRAIN, HostOptions.TERRAIN_STAGING);
        var stream = RenderOptions.Stream.ORPHAN;
        if (HostOptions.DOUBLE_BUFFER) {
            stream = HostOptions.STREAM_AHEAD ? RenderOptions.Stream.DOUBLE_TAIL : RenderOptions.Stream.DOUBLE;
        }
        return new RenderOptions(terrain, HostOptions.GPU_MODELS, HostOptions.GPU_PARTICLES,
                HostOptions.GPU_WEATHER, stream, HostOptions.DEFERRED_WORLD, HostOptions.TRACE_FRAMES);
    }

    public HostRenderer engine() { return engine; }

    public boolean reset(Minecraft game, LevelRenderer renderer, ClientLevel level, RenderBuffers buffers) {
        if (level == null || !WorldRendererGuard.accepted()) return false;
        epoch++;
        discardPending();
        if (engine == null) {
            if (!HostRenderer.supported()) {
                LogUtils.getLogger().warn("HaikalatHost skipped, essential OpenGL capabilities unavailable");
                return false;
            }
            var options = renderOptions();
            engine = new HostRenderer(options);
            LogUtils.getLogger().info("HaikalatHost owns renderLevel, {}", options);
        } else {
            engine.reload();
        }
        this.level = level;
        renderer.graphicsChanged();
        level.clearTintCaches();
        ItemBlockRenderTypes.setFancy(Minecraft.useFancyGraphics());
        ((HostLevel) renderer).host$distance(game.options.getEffectiveRenderDistance());
        view = new WorldView(game, renderer, level, buffers, coverage);
        submission.acquire();
        return true;
    }

    public void reload() {
        if (engine == null) return;
        epoch++;
        discardPending();
        engine.reload();
        view = null;
    }

    public void render(Minecraft game, LevelRenderer renderer, RenderBuffers buffers, DeltaTracker delta, boolean selection,
                       Camera camera, GameRenderer gameRenderer, LightTexture light, Matrix4f matrix, Matrix4f projection) {
        if (engine.active()) {
            if (!loggedRecursiveView) LogUtils.getLogger().warn("HaikalatHost skipped a recursive world view");
            loggedRecursiveView = true;
            return;
        }
        int lightmap = ViewState.prepare(light, level.getGameTime(), delta.getGameTimeDeltaPartialTick(false));
        var input = collect(game, renderer, buffers, delta, selection, camera, gameRenderer, light,
                matrix, projection);
        if (input != null) draw(renderer, input, lightmap);
    }

    /** Capture values on the client thread. Reload invalidates all outstanding page tickets. */
    public WorldInput collect(Minecraft game, LevelRenderer renderer, RenderBuffers buffers, DeltaTracker delta,
                              boolean selection, Camera camera, GameRenderer gameRenderer, LightTexture light,
                              Matrix4f matrix, Matrix4f projection) {
        if (engine == null || engine.active() || level != game.level) return null;
        if (view == null) view = new WorldView(game, renderer, level, buffers, coverage);
        int radius = game.options.getEffectiveRenderDistance();
        if (radius != (int) renderer.getLastViewDistance()) ((HostLevel) renderer).host$distance(radius);
        var current = view;
        var owner = engine;
        long ticket = pages.acquire();
        int index = CpuFrames.index(ticket);
        WorldView.Bindings started=null;
        try {
            var page = pages.write(ticket);
            var nativeView = current.bindings(delta, selection, camera, gameRenderer, light, matrix, projection);
            nativeView.beginWorld();
            started=nativeView;
            var input = current.collect(ticket, owner.generation(), page, nativeView);
            if (view != current || owner != engine || owner.generation() != input.generation()) return null;
            pages.publish(ticket);
            bindings[index] = nativeView;
            pending[index] = input;
            return input;
        } finally {
            if (pending[index] == null) {
                try { if (started!=null) started.endWorld(); }
                finally { pages.release(ticket); }
            }
        }
    }

    public void draw(LevelRenderer renderer, WorldInput input, int lightmap) {
        var owner = engine;
        long ticket = input.ticket();
        int index = CpuFrames.index(ticket);
        if (pending[index] != input) return;
        var current = view;
        pages.read(ticket);
        pending[index] = null;
        var args = bindings[index];
        bindings[index] = null;
        try {
            if (owner == null || current == null || owner.generation() != input.generation()) return;
            try {
                current.activate(args, input, lightmap);
                if (!owner.render(input, current, current.targets(), current.hooks())) return;
            } finally {
                current.release();
            }
            if (engine != owner || view != current || owner.generation() != input.generation()) return;
            if (monitor != null) monitor.sample(owner);
            var stats = owner.stats();
            ((HostLevel) renderer).host$counts(stats.renderedEntities(), stats.culledEntities());
        } finally {
            // Both the full-frame and world-only paths leave this scope before AFTER_LEVEL.
            try { args.endWorld(); }
            finally { pages.release(ticket); }
        }
    }

    /** Cancellation of a client frame cannot reclaim an independent world view. */
    public void discard(WorldInput input) {
        int index = CpuFrames.index(input.ticket());
        if (pending[index] != input) return;
        var args=bindings[index];
        pending[index] = null;
        bindings[index] = null;
        try { args.endWorld(); }
        finally { pages.release(input.ticket()); }
    }

    private void discardPending() {
        for (var input : pending) if (input != null) discard(input);
    }

    public boolean changed(Change change, int x, int y, int z) {
        return changed(null, change, x, y, z);
    }

    public void unloaded(ClientLevel source, int x, int z) {
        changed(source, Change.UNLOAD, x, 0, z);
    }

    /** Never enqueue a game object in a terrain page, or apply a late callback to a new world. */
    private boolean changed(ClientLevel source, Change change, int x, int y, int z) {
        long generation = epoch;
        var owner = engine;
        if (owner == null || change == Change.LIGHT && !WorldRendererGuard.bulkLighting()) return false;
        var game = Minecraft.getInstance();
        if (game.isSameThread()) {
            if (source == null || source == level) owner.sectionChanged(change, x, y, z);
        } else {
            game.execute(() -> {
                if (generation == epoch && engine == owner && (source == null || source == level))
                    owner.sectionChanged(change, x, y, z);
            });
        }
        return true;
    }

    public void forEach(Consumer<BlockEntity> action) {
        engine.blockEntities(key -> {
            var block = level.getBlockEntity(BlockPos.of(key));
            if (block != null && !block.isRemoved()) action.accept(block);
        });
    }

    public String statistics(int distance) {
        var s = engine.stats();
        return "C: " + s.rendered() + "/" + s.sections() + " D: " + distance + " Host queued " + s.pending()
                + ", building " + s.builds() + ", retired " + s.retired();
    }

    @Override public void close() {
        epoch++;
        discardPending();
        if (engine != null) {
            coverage.finish(row -> LogUtils.getLogger().info("HaikalatHost coverage {}", row));
            long start = System.nanoTime();
            try { engine.close(); }
            finally { submission.close(); }
            if (HostOptions.DIAGNOSTICS) LogUtils.getLogger().info("HaikalatHost world {}", engine.diagnostics());
            if (HostOptions.TRACE_FRAMES > 0) LogUtils.getLogger().info("HaikalatHost trace\n{}", engine.frameTrace());
            if (monitor != null && !engine.active()) monitor.drained(engine, System.nanoTime() - start);
        }
        engine = null;
        level = null;
        view = null;
    }
}
