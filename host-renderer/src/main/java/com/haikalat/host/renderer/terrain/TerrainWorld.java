package com.haikalat.host.renderer.terrain;

import com.haikalat.host.renderer.api.asset.Layer;
import com.haikalat.host.renderer.api.event.Fog;
import com.haikalat.host.renderer.api.input.FrameInput;
import com.haikalat.host.renderer.api.input.RenderOptions;
import com.haikalat.host.renderer.api.input.SectionInput;
import com.haikalat.host.renderer.api.interop.Target.Slot;
import com.haikalat.host.renderer.api.output.RenderStats;
import com.haikalat.host.renderer.api.output.TerrainStorage;
import com.haikalat.host.renderer.api.output.SectionView;
import java.util.function.Consumer;
import com.haikalat.host.renderer.diagnostics.Counters;
import com.haikalat.host.renderer.graph.WorldGraph;
import com.haikalat.host.renderer.scene.Frustum;
import com.haikalat.host.renderer.terrain.draw.TerrainDraw;
import com.haikalat.host.renderer.terrain.schedule.BuildScheduler;
import com.haikalat.host.renderer.terrain.section.LightUpdates;
import com.haikalat.host.renderer.terrain.section.SectionStore;
import com.haikalat.host.renderer.terrain.upload.TerrainArena;
import com.haikalat.host.renderer.terrain.visibility.VisibleSections;

import java.util.function.LongConsumer;

/** Single owner of build admission, residency, draw order and game readiness queries. */
public final class TerrainWorld implements AutoCloseable {
    private final TerrainArena arena;
    private final SectionStore store;
    private final VisibleSections visible;
    private final BuildScheduler scheduler;
    private final LightUpdates lights;
    private final TerrainDraw draws;
    private final Counters counters;
    private SectionInput assembling;
    private boolean reorder;
    private double sortX = Double.POSITIVE_INFINITY, sortY, sortZ;
    private int sortRow = -1;

    public TerrainWorld(Counters counters, RenderOptions.Terrain options) {
        this.counters = counters;
        arena = new TerrainArena(counters,options.compact(),options.staging());
        store = new SectionStore(arena::retire);
        visible = new VisibleSections(counters);
        scheduler = new BuildScheduler(store,visible,arena,counters,options);
        lights = new LightUpdates(store,section -> scheduler.dirty(section,false),counters);
        draws = new TerrainDraw(counters,options.gpuCull(),options.gpuFaces());
    }

    public void update(FrameInput f, SectionInput input, Frustum frustum) {
        lights.reset();
        arena.collect();
        store.synchronize(f,input);
        scheduler.beginFrame(f);
        reorder = visible.update(store,f,frustum);
    }

    public void build(FrameInput f, SectionInput input) {
        lights.reset();
        assembling = input;
        try {
            scheduler.update(f,input,reorder);
        } finally {
            assembling = null;
        }
        sort(f);
        // CPU capture and water sorting can overlap worker builds. Publish any
        // already completed work before the first terrain table is recorded.
        scheduler.publishReady(f);
    }

    private void sort(FrameInput f) {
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

    public void lightChanged(int x, int y, int z) {
        lights.changed(x,y,z,assembling);
    }

    public void dirty(int x, int y, int z, boolean urgent) {
        if (assembling != null) assembling.invalidateColumn(x,z);
        var section = store.find(x,y,z);
        if (section != null) scheduler.dirty(section,urgent);
    }

    public void loaded(int x,int z) {
        if (assembling != null) assembling.invalidateColumn(x,z);
        store.loaded(x,z);
        scheduler.loaded(x,z);
    }
    public void unloaded(int x, int z) {
        if (assembling != null) assembling.invalidateColumn(x,z);
        store.unload(x,z);
    }
    public void invalidate() { visible.invalidate(); }

    public boolean compiled(int x, int y, int z) {
        var section = store.find(x,y,z);
        return section != null && section.compiled;
    }

    public long indexUpdates(int x, int y, int z) {
        var section = store.find(x,y,z);
        return section == null ? -1 : section.indexUpdates;
    }

    public boolean visible(int x, int y, int z) {
        var section = store.find(x,y,z);
        return section != null && section.row >= 0 && section.compiled;
    }

    public boolean drained() { return scheduler.drained() && visible.current(store); }
    public int readyToUpload() { return scheduler.readyToUpload(); }
    public int idleWorkers() { return scheduler.idleWorkers(); }
    public void submitted() { visible.submitted(); }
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
            int[] n=s.mesh==null?null:s.mesh.count;
            sink.accept(new SectionView(s.x*16,s.y*16,s.z*16,s.publication,s.dirty,
                    n==null?0:n[0],n==null?0:n[1],n==null?0:n[2],n==null?0:n[3],n==null?0:n[4]));
        }
    }
    public void localEntities(LongConsumer sink) { visible.blockEntities(sink); }
    public void globalEntities(LongConsumer sink) { store.globalEntities(sink); }

    public void debug(com.haikalat.host.renderer.api.input.OverlayInput.SectionSink sink) {
        for (int i=0; i<visible.size(); i++) {
            var s=visible.get(i);
            sink.section(s.x*16,s.y*16,s.z*16,s.entrances,s.connectivity,s.compiled);
        }
    }

    public RenderStats stats() {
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
