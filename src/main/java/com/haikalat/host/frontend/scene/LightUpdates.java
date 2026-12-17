package com.haikalat.host.frontend.scene;

import com.haikalat.host.integration.HostOptions;
import com.haikalat.host.integration.WorldRendererGuard;
import com.mojang.logging.LogUtils;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;
import net.minecraft.util.profiling.ProfilerFiller;

/** Limit lighting invalidation to the current view, before its section snapshots are taken. */
public final class LightUpdates {
    public interface Access {
        void haikalatHost$lighting(LightUpdates updates);
    }

    private static final int MAX_POLLS = 8;
    private static final long POLL_WINDOW_NS = 1_500_000L;
    private Thread owner;
    private long marked, outside, repeated, extraPolls;

    public void update(ClientLevel level, ViewArea view, ProfilerFiller profiler) {
        Access active = view instanceof Access access && view.getClass() == ViewArea.class
                && level.getClass() == ClientLevel.class && WorldRendererGuard.stockLighting() ? access : null;
        if (active != null) {
            owner = Thread.currentThread();
            active.haikalatHost$lighting(this);
        }
        try {
            profiler.popPush("light_update_queue");
            // Adjacent column packets invalidate overlapping 3x3 neighborhoods. Consume a
            // short FIFO burst before baking, without waiting for another packet or thread.
            long start = active != null && !level.isLightUpdateQueueEmpty() ? System.nanoTime() : 0;
            level.pollLightUpdates();
            if (start != 0) {
                for (int i = 1; i < MAX_POLLS && !level.isLightUpdateQueueEmpty()
                        && System.nanoTime() - start < POLL_WINDOW_NS; i++) {
                    level.pollLightUpdates();
                    extraPolls++;
                }
            }
            profiler.popPush("light_updates");
            level.getChunkSource().getLightEngine().runLightUpdates();
        } finally {
            if (active != null) {
                active.haikalatHost$lighting(null);
                owner = null;
            }
        }
    }

    public boolean mark(RenderSection section, int x, int y, int z) {
        if (Thread.currentThread() != owner || section.getClass() != RenderSection.class) return true;
        // ViewArea indexes a ring with floorMod in all three axes. A light update beyond
        // either edge must not invalidate its opposite. setOrigin dirties a reused slot.
        var origin = section.getOrigin();
        if (origin.getX() >> 4 != x || origin.getY() >> 4 != y || origin.getZ() >> 4 != z) {
            outside++;
            return false;
        }
        if (section.isDirty()) {
            repeated++;
            return false;
        }
        marked++;
        return true;
    }

    public void report() {
        if (HostOptions.TERRAIN_STATS && marked + outside + repeated != 0) {
            LogUtils.getLogger().info("Haikalat lighting: marked={} outside={} repeated={} extra_polls={}",
                    marked, outside, repeated, extraPolls);
        }
    }
}
