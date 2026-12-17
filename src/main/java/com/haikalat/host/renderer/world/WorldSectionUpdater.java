package com.haikalat.host.renderer.world;

import com.haikalat.host.frontend.scene.SectionAccess;
import com.haikalat.host.integration.ClientRenderRuntime;
import com.haikalat.host.integration.HostOptions;
import com.haikalat.host.renderer.terrain.WorldTerrain;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.PrioritizeChunkUpdates;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.RenderRegionCache;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;

import java.util.ArrayList;

/** World-owned scheduling. The installed dispatcher still creates tasks and runs NeoForge hooks. */
final class WorldSectionUpdater {
    private final ArrayList<RenderSection> async = new ArrayList<>();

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
            for (int i = 0; i < visible.size(); i++) {
                var section = visible.get(i);
                var pos = dirtyPosition(section);
                if (pos == null || !light.lightOnInSection(pos)) continue;
                var priority = game.options.prioritizeChunkUpdates().get();
                if (!synchronous(priority, section, eye)) {
                    async.add(section);
                    continue;
                }
                profiler.push("build_near_sync");
                try {
                    if (regions == null) regions = new RenderRegionCache();
                    dispatcher.rebuildSectionSync(section, regions);
                    section.setNotDirty();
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
                var section = async.get(i);
                section.rebuildSectionAsync(dispatcher, regions);
                section.setNotDirty();
            }
            return true;
        } finally {
            async.clear();
            profiler.pop();
        }
    }

    private static SectionPos dirtyPosition(RenderSection section) {
        if (section.getClass() != RenderSection.class) {
            // Preserve virtual call order for a mod's section without replaying earlier work.
            var pos = SectionPos.of(section.getOrigin());
            return section.isDirty() ? pos : null;
        }
        if (!section.isDirty()) return null;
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
