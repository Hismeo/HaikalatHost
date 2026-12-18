package com.haikalat.host.minecraft.lifecycle;

import com.haikalat.host.bootstrap.HostOptions;
import com.haikalat.host.bootstrap.WorldRendererGuard;
import com.haikalat.host.diagnostics.DrawCoverage;
import com.haikalat.host.minecraft.access.HostLevel;
import com.haikalat.host.minecraft.blaze3d.ViewState;
import com.haikalat.host.renderer.api.HostRenderer;
import com.haikalat.host.renderer.api.input.RenderOptions;
import com.haikalat.host.renderer.api.input.WorldInput;
import com.haikalat.host.renderer.api.interop.Target.Slot;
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
    private HostRenderer engine;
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
        return true;
    }

    public void reload() {
        if (engine == null) return;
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
                matrix, projection, lightmap);
        if (input != null) draw(renderer, input);
    }

    /** Borrow this view only until draw returns. Reload or level replacement may invalidate it. */
    public WorldInput collect(Minecraft game, LevelRenderer renderer, RenderBuffers buffers, DeltaTracker delta,
                              boolean selection, Camera camera, GameRenderer gameRenderer, LightTexture light,
                              Matrix4f matrix, Matrix4f projection, int lightmap) {
        if (engine == null || engine.active() || level != game.level) return null;
        if (view == null) view = new WorldView(game, renderer, level, buffers, coverage);
        int radius = game.options.getEffectiveRenderDistance();
        if (radius != (int) renderer.getLastViewDistance()) ((HostLevel) renderer).host$distance(radius);
        WorldView current = view;
        var main = current.targets().find(Slot.MAIN);
        if (main == null || !main.valid()) return null;
        current.collect(delta, selection, camera, gameRenderer, light, matrix, projection, lightmap);
        return current;
    }

    public void draw(LevelRenderer renderer, WorldInput input) {
        var owner = engine;
        if (owner == null || input != view || !owner.render(input)) return;
        if (monitor != null) monitor.sample(owner);
        var stats = owner.stats();
        ((HostLevel) renderer).host$counts(stats.renderedEntities(), stats.culledEntities());
    }

    public boolean lightChanged(int x, int y, int z) {
        var owner = engine;
        if (owner == null || !WorldRendererGuard.bulkLighting()) return false;
        var game = Minecraft.getInstance();
        if (game.isSameThread()) owner.lightChanged(x, y, z);
        else game.execute(() -> { if (engine == owner) owner.lightChanged(x, y, z); });
        return true;
    }

    public void dirty(int x, int y, int z, boolean player) {
        var game = Minecraft.getInstance();
        var owner = engine;
        if (game.isSameThread()) owner.dirty(x, y, z, player);
        else game.execute(() -> { if (engine == owner) owner.dirty(x, y, z, player); });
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
        if (engine != null) {
            coverage.finish(row -> LogUtils.getLogger().info("HaikalatHost coverage {}", row));
            long start = System.nanoTime();
            engine.close();
            if (HostOptions.DIAGNOSTICS) LogUtils.getLogger().info("HaikalatHost world {}", engine.diagnostics());
            if (HostOptions.TRACE_FRAMES > 0) LogUtils.getLogger().info("HaikalatHost trace\n{}", engine.frameTrace());
            if (monitor != null && !engine.active()) monitor.drained(engine, System.nanoTime() - start);
        }
        engine = null;
        level = null;
        view = null;
    }
}
