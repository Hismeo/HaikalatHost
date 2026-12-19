package com.haikalat.host.renderer.terrain;

import com.haikalat.host.renderer.api.asset.Layer;
import com.haikalat.host.renderer.api.event.Fog;
import com.haikalat.host.renderer.api.input.FrameInput;
import com.haikalat.host.renderer.api.input.RenderOptions;
import com.haikalat.host.renderer.api.interop.Target.Slot;
import com.haikalat.host.renderer.api.output.RenderStats;
import com.haikalat.host.renderer.api.output.TerrainStorage;
import com.haikalat.host.renderer.api.output.SectionView;
import java.util.function.Consumer;
import com.haikalat.host.renderer.diagnostics.Counters;
import com.haikalat.host.renderer.graph.WorldGraph;
import com.haikalat.host.renderer.terrain.draw.TerrainDraw;
import com.haikalat.host.renderer.terrain.schedule.BuildScheduler;
import com.haikalat.host.renderer.terrain.section.SectionStore;
import com.haikalat.host.renderer.terrain.upload.TerrainArena;
import com.haikalat.host.renderer.terrain.visibility.VisibleSections;
import it.unimi.dsi.fastutil.longs.LongArrayList;

import java.util.function.LongConsumer;

/** Upload and draw consume worker results and published section state, never a live game source. */
public final class TerrainWorld implements AutoCloseable {
    private final TerrainArena arena;
    private final SectionStore store;
    private final VisibleSections visible;
    private final BuildScheduler scheduler;
    private final TerrainCollector collector;
    private final LongArrayList locals = new LongArrayList(), globals = new LongArrayList();
    private final LongConsumer localPosition = locals::add, globalPosition = globals::add;
    private RenderStats published = RenderStats.EMPTY;
    private boolean ready;
    private final TerrainDraw draws;
    private final Counters counters;
    private double sortX = Double.POSITIVE_INFINITY, sortY, sortZ;
    private int sortRow = -1;

    public TerrainWorld(Counters counters, RenderOptions.Terrain options) {
        this.counters = counters;
        arena = new TerrainArena(counters,options.compact(),options.staging());
        store = new SectionStore(arena::retire);
        visible = new VisibleSections(counters);
        scheduler = new BuildScheduler(store,visible,arena,counters,options);
        collector = new TerrainCollector(store, visible, scheduler, counters);
        draws = new TerrainDraw(counters,options.gpuCull(),options.gpuFaces());
    }

    public TerrainCollector collector() { return collector; }

    /** Complete last frame's jobs before computing visibility for this frame. */
    public void beginUpload(FrameInput frame) {
        arena.collect();
        scheduler.beginFrame(frame);
    }

    public void finishUpload(FrameInput frame, boolean reorder) {
        sort(frame, reorder);
        scheduler.publishEdits(frame);
        if (store.queries().publish() || reorder) {
            locals.clear();
            globals.clear();
            visible.blockEntities(localPosition);
            store.globalEntities(globalPosition);
        }
        ready = scheduler.drained() && visible.current(store);
    }

    private void sort(FrameInput f, boolean reorder) {
        double dx=f.x()-sortX, dy=f.y()-sortY, dz=f.z()-sortZ;
        var rows = visible.layer(Layer.TRANSLUCENT);
        if (reorder || dx*dx+dy*dy+dz*dz > 1) {
            sortX=f.x(); sortY=f.y(); sortZ=f.z();
            sortRow = rows.nextSetBit(0);
        }
        // A continuation visits distant water even if the camera stops immediately.
        for (int i = 0; i < 24 && sortRow >= 0; i++) {
            var s = visible.get(sortRow);
            if (s.mesh != null && arena.sort(s.mesh,(float)(f.x()-s.x*16),(float)(f.y()-s.y*16),(float)(f.z()-s.z*16))) {
                s.indexUpdates++;
                counters.indexUpdates++;
            }
            sortRow = rows.nextSetBit(sortRow+1);
        }
    }

    public void draw(WorldGraph graph, Slot slot, Layer layer, FrameInput f, Fog fog) {
        draws.draw(graph,slot,layer,f,visible,fog);
    }

    public boolean compiled(int x, int y, int z) {
        return !collector.removed(x, z) && store.queries().compiled(x, y, z);
    }

    public long indexUpdates(int x, int y, int z) {
        var section = store.find(x,y,z);
        return section == null ? -1 : section.indexUpdates;
    }

    public boolean visible(int x, int y, int z) {
        return !collector.removed(x, z) && store.queries().visible(x, y, z);
    }

    public boolean drained() { return ready && !collector.pending(); }
    public int readyToUpload() { return scheduler.readyToUpload(); }
    public int idleWorkers() { return scheduler.idleWorkers(); }
    public void submitted() {
        visible.submitted();
        published = snapshot();
    }
    public TerrainStorage storage() { return arena.storage(); }

    public long signature() {
        if (visible.rendered()==0) return 0;
        long hash=1;
        for (int i=0;i<visible.size();i++) {
            var s=visible.get(i);
            hash=31*hash+com.haikalat.host.renderer.api.input.Cell.section(s.x,s.y,s.z);
            hash=31*hash+s.publication;
        }
        return hash;
    }

    public int copySections(long[] origins, long[] publications, byte[] flags) {
        int size = visible.size();
        if (origins.length < size || publications.length < size || flags.length < size) return -size;
        for (int i = 0; i < size; i++) {
            var s = visible.get(i);
            origins[i] = com.haikalat.host.renderer.api.input.Cell.block(s.x*16, s.y*16, s.z*16);
            publications[i] = s.publication;
            flags[i] = (byte)((s.dirty ? SectionView.DIRTY : 0) | (s.mesh != null ? SectionView.RENDERABLE : 0));
        }
        return size;
    }

    public void inspect(Consumer<SectionView> sink) {
        for (int i=0;i<visible.size();i++) {
            var s=visible.get(i);
            var n=s.mesh;
            sink.accept(new SectionView(s.x*16,s.y*16,s.z*16,s.publication,s.dirty,
                    n==null?0:n.totalIndices(0),n==null?0:n.totalIndices(1),n==null?0:n.totalIndices(2),n==null?0:n.totalIndices(3),n==null?0:n.totalIndices(4)));
        }
    }
    public void localEntities(LongConsumer sink) { locals.forEach(sink); }
    public void globalEntities(LongConsumer sink) { globals.forEach(sink); }

    public RenderStats stats() { return published; }

    private RenderStats snapshot() {
        return new RenderStats(store.size(),visible.rendered(),scheduler.building(),scheduler.pending(),arena.pending(),
                counters.renderedEntities,counters.culledEntities,counters.submitted,counters.callbacks,counters.handoffs,
                counters.externalDraws,counters.discarded);
    }

    @Override public void close() {
        try {
            scheduler.close();
        } finally {
            store.clear();
            draws.close();
            arena.close();
        }
    }
}
