package com.haikalat.check.performance;

import com.haikalat.check.performance.mixin.VisibleSectionsAccessor;
import it.unimi.dsi.fastutil.longs.Long2ReferenceOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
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
    private Long2LongOpenHashMap lastHost = new Long2LongOpenHashMap(2048);
    private Long2LongOpenHashMap hostRows = new Long2LongOpenHashMap(2048);
    private long[] keys = new long[4096], versions = new long[4096];
    private byte[] flags = new byte[4096];
    private final int[] counts = new int[4];
    private int step;
    private long arrived, next;

    void sample(Minecraft game, int waypoint, long now, int loads, int unloads, boolean endpoint, boolean last) {
        if (waypoint != step) {
            step = waypoint;
            arrived = now;
            previous.clear();
            lastHost.clear();
        } else if (!last && now < next) {
            return;
        }
        long start = System.nanoTime();
        var renderer = game.levelRenderer;
        var host = HostSections.active(renderer);
        if (host != null) {
            sampleHost(game, host, now, start, loads, unloads);
            next = now + (endpoint ? 4_000_000L : 10_000_000L);
            return;
        }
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

    private void observed(long key, long version, boolean dirty, boolean renderable) {
        if (dirty) counts[0]++;
        if (version == 0) counts[1]++;
        if (!renderable) return;
        hostRows.put(key,version);
        long prior=lastHost.get(key);
        if (prior==0) counts[2]++;
        else if (prior!=version) counts[3]++;
    }

    private void sampleHost(Minecraft game,HostSections host,long now,long start,int loads,int unloads) {
        java.util.Arrays.fill(counts,0);
        hostRows.clear();
        if (host.hasCopy()) {
            int size=host.copy(keys,versions,flags);
            if (size < 0) {
                int capacity=Math.max(keys.length*2,-size);
                keys=new long[capacity];
                versions=new long[capacity];
                flags=new byte[capacity];
                size=host.copy(keys,versions,flags);
                if (size < 0) throw new IllegalStateException("Visibility changed during inspection");
            }
            for (int i=0;i<size;i++) observed(keys[i],versions[i],(flags[i]&1)!=0,(flags[i]&2)!=0);
        } else host.visit(row -> observed(row.key(),row.publication(),row.dirty(),row.renderable()));
        int removed=lastHost.size()+counts[2]-hostRows.size();
        boolean ready=game.levelRenderer.hasRenderedAllSections();
        int queued=host.pending(), uploads=host.uploads();
        if (ready && (queued!=0 || uploads!=0 || counts[0]!=0 || counts[1]!=0 || host.building()!=0)) {
            throw new IllegalStateException("Host reported ready at step "+step+" with queued="+queued
                    +", uploads="+uploads+", dirty="+counts[0]+", uncompiled="+counts[1]+", builds="+host.building());
        }
        rows.append(step).append(',').append(now-arrived).append(',')
                .append(game.level.getChunkSource().getLoadedChunksCount()).append(',')
                .append(loads).append(',').append(unloads).append(',').append(hostRows.size()).append(',')
                .append(ready?1:0).append(',')
                .append(queued).append(',').append(uploads).append(',').append(host.idle())
                .append(',').append(counts[0]).append(',').append(counts[1])
                .append(',').append(counts[2]).append(',').append(removed).append(',').append(counts[3])
                .append(',').append(System.nanoTime()-start).append('\n');
        var swap=hostRows;
        hostRows=lastHost;
        lastHost=swap;
    }

    void save() throws IOException {
        Files.writeString(Path.of("section-trace.csv"), rows);
    }
}
