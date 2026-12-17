package com.haikalat.check.performance;

import com.haikalat.check.performance.mixin.VisibleSectionsAccessor;
import it.unimi.dsi.fastutil.longs.Long2ReferenceOpenHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.CompiledSection;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Optional observations after rendering. Never used to release a waypoint or stop a leg. */
final class SectionTiming {
    private final StringBuilder rows = new StringBuilder("step,elapsed_ns,chunks,loads,unloads,rendered,reported_ready,"
            + "queued,uploads,free,dirty,uncompiled,added,removed,replaced,observer_ns\n");
    private Long2ReferenceOpenHashMap<CompiledSection> previous = new Long2ReferenceOpenHashMap<>(2048);
    private Long2ReferenceOpenHashMap<CompiledSection> current = new Long2ReferenceOpenHashMap<>(2048);
    private int step;
    private long arrived, next;

    void sample(Minecraft game, int waypoint, long now, int loads, int unloads, boolean endpoint, boolean last) {
        if (waypoint != step) {
            step = waypoint;
            arrived = now;
            previous.clear();
        } else if (!last && now < next) {
            return;
        }
        long start = System.nanoTime();
        var renderer = game.levelRenderer;
        var dispatcher = renderer.getSectionRenderDispatcher();
        int dirty = 0, uncompiled = 0, added = 0, replaced = 0;
        var sections = ((VisibleSectionsAccessor) renderer).hostperf$visibleSections();
        current.clear();
        for (int i = 0; i < sections.size(); i++) {
            var section = sections.get(i);
            if (section.isDirty()) dirty++;
            var mesh = section.getCompiled();
            if (mesh == CompiledSection.UNCOMPILED) uncompiled++;
            if (mesh.hasNoRenderableLayers()) continue;
            // Slot identity is reused when the view crosses a chunk boundary.
            long key = section.getOrigin().asLong();
            current.put(key, mesh);
            var old = previous.get(key);
            if (old == null) added++;
            else if (old != mesh) replaced++;
        }
        int removed = previous.size() + added - current.size();
        rows.append(step).append(',').append(now - arrived).append(',')
                .append(game.level.getChunkSource().getLoadedChunksCount()).append(',')
                .append(loads).append(',').append(unloads).append(',').append(current.size()).append(',')
                .append(renderer.hasRenderedAllSections() ? 1 : 0).append(',')
                .append(dispatcher.getToBatchCount()).append(',').append(dispatcher.getToUpload()).append(',')
                .append(dispatcher.getFreeBufferCount()).append(',').append(dirty).append(',').append(uncompiled)
                .append(',').append(added).append(',').append(removed).append(',').append(replaced)
                .append(',').append(System.nanoTime() - start).append('\n');
        var swap = previous;
        previous = current;
        current = swap;
        next = now + (endpoint ? 4_000_000L : 10_000_000L);
    }

    void save() throws IOException {
        Files.writeString(Path.of("section-trace.csv"), rows);
    }
}
