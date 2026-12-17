package com.haikalat.host.renderer.world;

import com.haikalat.host.frontend.scene.DirtySections;
import com.haikalat.host.frontend.scene.SectionCells;
import com.haikalat.host.frontend.scene.SectionAccess;
import com.haikalat.host.frontend.scene.SectionVisibility;
import com.haikalat.host.integration.ClientRenderRuntime;
import com.haikalat.host.integration.HostOptions;
import com.haikalat.host.integration.WorldRendererGuard;
import com.haikalat.host.mixin.RebuildTaskAccess;
import com.haikalat.host.mixin.SectionDispatcherAccess;
import com.haikalat.host.renderer.terrain.WorldTerrain;
import com.mojang.logging.LogUtils;
import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.PrioritizeChunkUpdates;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.RenderRegionCache;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;

import java.util.ArrayList;

/** World-owned scheduling. The installed dispatcher still creates tasks and runs NeoForge hooks. */
final class WorldSectionUpdater {
    private final ArrayList<RenderSection> async = new ArrayList<>();
    private final DirtySections dirty = new DirtySections();
    private final Long2ByteOpenHashMap neighbors = new Long2ByteOpenHashMap();
    private final long initialScans = HostOptions.TERRAIN_STATS ? SectionCells.scans() : 0;
    private final long initialAir = HostOptions.TERRAIN_STATS ? SectionCells.air() : 0;
    private final long initialEnclosed = HostOptions.TERRAIN_STATS ? SectionCells.enclosed() : 0;
    private final long initialRevisits = HostOptions.TERRAIN_STATS ? SectionVisibility.revisits() : 0;
    private long views, clean, inlineEmpty, scheduled, synchronous, earlyDrains, waiting, columnChecks;

    /** A finished mesh holds its worker's builder pack until the upload future completes. */
    void releaseBuilders(LevelRenderer renderer) {
        if (!WorldRendererGuard.stockUploads() || renderer.getClass() != LevelRenderer.class) return;
        var dispatcher = renderer.getSectionRenderDispatcher();
        if (dispatcher == null || dispatcher.getClass() != SectionRenderDispatcher.class
                || dispatcher.getToBatchCount() == 0 || dispatcher.getFreeBufferCount() != 0
                || dispatcher.getToUpload() == 0) return;
        // Let the next workers run during lighting, sky and visibility. The usual drain
        // before admission still handles work completed during those passes.
        dispatcher.uploadAllPendingUploads();
        earlyDrains++;
    }

    /** Only decline before any uploads, synchronous rebuilds or other observable work. */
    boolean update(Minecraft game, LevelRenderer renderer, ClientLevel level, Camera camera,
                   WorldTerrain terrain, ClientRenderRuntime runtime) {
        if (!runtime.ownsView(game) || game.level != level || game.levelRenderer != renderer
                || renderer.getClass() != LevelRenderer.class) return false;
        var visible = terrain.haikalatHost$visibleSections();
        var dispatcher = renderer.getSectionRenderDispatcher();
        if (visible == null || visible.getClass() != ObjectArrayList.class
                || dispatcher == null || dispatcher.getClass() != SectionRenderDispatcher.class) return false;

        var profiler = game.getProfiler();
        profiler.push("populate_sections_to_compile");
        try {
            var light = level.getLightEngine();
            var eye = camera.getBlockPosition();
            // Chunk and model-data snapshots may be shared within this update only.
            RenderRegionCache regions = null;
            int count = WorldRendererGuard.stockDirty() ? dirty.collect(visible.elements(), visible.size()) : -1;
            views++;
            if (count == 0) clean++;
            boolean checkColumns = count > 0 && WorldRendererGuard.stockNeighbors()
                    && level.getClass() == ClientLevel.class && level.getChunkSource().getClass() == ClientChunkCache.class
                    && camera == game.gameRenderer.getMainCamera();
            int next = 0, row = 0;
            while (count >= 0 ? next < count : row < visible.size()) {
                if (count >= 0) row = dirty.row(next++);
                var section = visible.get(row++);
                var pos = count >= 0 ? position(section) : dirtyPosition(section);
                if (pos == null || !light.lightOnInSection(pos)) continue;
                var priority = game.options.prioritizeChunkUpdates().get();
                if (!synchronous(priority, section, eye)) {
                    // A task missing a horizontal neighbor cancels before compiling.
                    // Keep the dirty row, but cancel any obsolete work just as createCompileTask would.
                    if (checkColumns && section instanceof SectionAccess access && !section.isDirtyFromPlayer()
                            && missingNeighbors(section, pos, eye)) {
                        access.haikalatHost$cancelPending();
                        waiting++;
                        continue;
                    }
                    async.add(section);
                    continue;
                }
                profiler.push("build_near_sync");
                try {
                    if (regions == null) regions = new RenderRegionCache();
                    dispatcher.rebuildSectionSync(section, regions);
                    section.setNotDirty();
                    synchronous++;
                    // A synchronous compiler invokes mod code. Only the unvisited suffix
                    // remains ours, and its membership and dirty flags can both have changed.
                    dirty.clear();
                    checkColumns = false;
                    count = -1;
                } finally {
                    profiler.pop();
                }
            }
            // Uploads can finish on an otherwise clean frame. Drain before testing queue pressure.
            profiler.popPush("upload");
            dispatcher.uploadAllPendingUploads();
            profiler.popPush("schedule_async_compile");
            if (HostOptions.SECTION_BUDGET > 0) runtime.selectSections(dispatcher, async);
            if (!async.isEmpty() && regions == null) regions = new RenderRegionCache();
            for (int i = 0; i < async.size(); i++) {
                dispatch(async.get(i), dispatcher, regions);
            }
            return true;
        } finally {
            async.clear();
            neighbors.clear();
            profiler.pop();
        }
    }

    private boolean missingNeighbors(RenderSection section, SectionPos pos, BlockPos eye) {
        // Inside the 24-block exemption the answer can differ at each Y. The eye here
        // is floored, so leave one extra block for its fractional component.
        if (Math.abs(pos.minBlockX() + 8 - eye.getX()) <= 25
                && Math.abs(pos.minBlockZ() + 8 - eye.getZ()) <= 25) return false;
        long column = ChunkPos.asLong(pos.x(), pos.z());
        byte ready = neighbors.get(column);
        if (ready == 0) {
            ready = (byte) (section.hasAllNeighbors() ? 1 : -1);
            neighbors.put(column, ready);
            columnChecks++;
        }
        return ready < 0;
    }

    private void dispatch(RenderSection section, SectionRenderDispatcher dispatcher, RenderRegionCache regions) {
        if (section.getClass() != RenderSection.class || !WorldRendererGuard.stockTaskCreation()
                || !WorldRendererGuard.stockRebuild() || !(dispatcher instanceof SectionDispatcherAccess access)) {
            section.rebuildSectionAsync(dispatcher, regions);
        } else {
            // This call still cancels stale tasks, gathers NeoForge's additional renderers
            // and snapshots model data. A null region *after* that event is the only proof
            // that no builder, mesh upload or worker is needed. Never create the task twice.
            var task = section.createCompileTask(regions);
            if (task instanceof RebuildTaskAccess rebuild && rebuild.haikalatHost$region() == null
                    && !access.haikalatHost$closed()) {
                // Keep vanilla's global block-entity removal, EMPTY publication and
                // occlusion notification. A cancellation during doTask may dirty it again.
                section.setNotDirty();
                rebuild.haikalatHost$run(access.haikalatHost$fixedBuffers());
                if (section.isDirty()) waiting++;
                else inlineEmpty++;
                return;
            }
            dispatcher.schedule(task);
        }
        section.setNotDirty();
        scheduled++;
    }

    void close() {
        dirty.clear();
        if (HostOptions.TERRAIN_STATS && views != 0) {
            LogUtils.getLogger().info("Haikalat section updates: views={} clean={} inline_empty={} scheduled={} synchronous={} early_drains={}",
                    views, clean, inlineEmpty, scheduled, synchronous, earlyDrains);
            LogUtils.getLogger().info("Haikalat section scans: scans={} air={} enclosed={}",
                    SectionCells.scans() - initialScans, SectionCells.air() - initialAir, SectionCells.enclosed() - initialEnclosed);
            LogUtils.getLogger().info("Haikalat neighbor checks: columns={} waiting={}", columnChecks, waiting);
            LogUtils.getLogger().info("Haikalat visibility checks: revisited={} active={}",
                    SectionVisibility.revisits() - initialRevisits, WorldRendererGuard.stockVisibility());
        }
    }

    private static SectionPos dirtyPosition(RenderSection section) {
        if (section.getClass() != RenderSection.class) {
            // Preserve virtual call order for a mod's section without replaying earlier work.
            var pos = SectionPos.of(section.getOrigin());
            return section.isDirty() ? pos : null;
        }
        return section.isDirty() ? position(section) : null;
    }

    private static SectionPos position(RenderSection section) {
        var origin = section.getOrigin();
        return section instanceof SectionAccess access
                ? access.haikalatHost$coordinates(origin) : SectionPos.of(origin);
    }

    private static boolean synchronous(PrioritizeChunkUpdates priority, RenderSection section, BlockPos eye) {
        if (priority == PrioritizeChunkUpdates.NEARBY) {
            return nearby(section.getOrigin(), eye) || section.isDirtyFromPlayer();
        }
        return priority == PrioritizeChunkUpdates.PLAYER_AFFECTED && section.isDirtyFromPlayer();
    }

    static boolean nearby(BlockPos origin, BlockPos eye) {
        double dx = origin.getX() + 8.0 - eye.getX();
        double dy = origin.getY() + 8.0 - eye.getY();
        double dz = origin.getZ() + 8.0 - eye.getZ();
        return dx * dx + dy * dy + dz * dz < 768.0;
    }
}
