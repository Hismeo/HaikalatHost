package com.haikalat.host.renderer.terrain;

import com.haikalat.host.renderer.api.asset.Layer;
import com.haikalat.host.renderer.api.input.RenderOptions;
import com.haikalat.host.renderer.api.input.SectionInput.Change;
import com.haikalat.host.renderer.diagnostics.Counters;
import com.haikalat.host.renderer.scene.Frustum;
import com.haikalat.host.renderer.terrain.mesh.SectionMesh;
import com.haikalat.host.renderer.terrain.schedule.BuildScheduler;
import com.haikalat.host.renderer.terrain.section.SectionStore;
import com.haikalat.host.renderer.terrain.upload.TerrainArena.Slice;
import com.haikalat.host.renderer.terrain.visibility.VisibleSections;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static com.haikalat.host.renderer.api.input.SectionInput.Change.*;
import static org.junit.jupiter.api.Assertions.*;

class SectionChangesTest {
    @Test void synchronousUnloadsRebuildTheDrawRowsWithoutRecapturingOrLosingNewWork() throws Exception {
        var counters = new Counters();
        var retired = new ArrayList<Slice>();
        var store = new SectionStore(retired::add);
        var visible = new VisibleSections(counters);
        var frame = Inputs.frame(1,1,1);
        var frustum = new Frustum();
        try (var scheduler = new BuildScheduler(store,visible,null,counters,new RenderOptions.Terrain(1,false,false,false))) {
            var collector = new TerrainCollector(store,visible,scheduler,counters);
            var input = new Inputs() {
                @Override public boolean loaded(int x,int z) { return z==0 && (x==-1 || x==0 || x==2); }
                @Override public long knownAir(int x,int z,int min,int height) { return 1; }
                @Override public boolean finishAir(int x,int y,int z) { return x==2; }
                @Override public Snapshot capture(int x,int y,int z) {
                    assertEquals(0,x);
                    captures++;
                    collector.change(UNLOAD,-1,0,0);
                    collector.change(UNLOAD,0,0,0);
                    return null;
                }
            };
            collector.prepare(frame,input,frustum);
            assertTrue(collector.select(frame,frustum));
            // Publish a visible water row and local entity without allocating GPU storage.
            var constructor = Slice.class.getDeclaredConstructors()[0];
            constructor.setAccessible(true);
            var water = (Slice)constructor.newInstance(SectionMesh.EMPTY,null,null,null,null,1L,null);
            water.count[Layer.TRANSLUCENT.ordinal()] = 6;
            store.publish(store.find(-1,0,0),new SectionMesh(SectionMesh.EMPTY.layers(),SectionMesh.OPEN,
                    new long[]{17L},SectionMesh.NO_ENTITIES,0),water);
            visible.water().begin(true);
            assertNotNull(visible.water().next());
            assertFalse(collector.select(frame,frustum));
            boolean changed = collector.capture(frame,input,false,frustum);
            assertEquals(List.of(water),retired);
            assertTrue(visible.layer(Layer.TRANSLUCENT).isEmpty());
            assertNull(visible.water().next());
            visible.blockEntities(pos -> fail("Unloaded entity still visible"));
            assertTrue(changed);
            assertEquals(1,input.captures);
            assertEquals(1,input.end);
            assertEquals(1,visible.size());
            assertSame(store.find(2,0,0),visible.get(0));
            assertTrue(scheduler.drained());
            assertTrue(collector.pending(),"Newly exposed work needs its own admission round");
            assertFalse(collector.capture(frame,input,false,frustum));
            assertTrue(store.find(2,0,0).compiled);
            assertFalse(collector.pending());
        }
    }

    @Test void orderedChangesRetainReplacementsAndPriorityAcrossGrowthAndReuse() {
        var deltas = new SectionChanges();
        deltas.add(UNLOAD, -4, 0, 7);
        deltas.add(LOAD, -4, 0, 7);
        deltas.add(DIRTY, -4, -2, 7);
        deltas.add(DIRTY, -4, -2, 7);
        deltas.add(URGENT, -4, -2, 7);
        deltas.add(VISIBILITY, 0, 0, 0);
        for (int i = 0; i < 1024; i++) deltas.add(LIGHT, i, -10, -i);
        deltas.add(VISIBILITY, 0, 0, 0);
        assertTrue(deltas.removed(-4, 7));
        assertFalse(deltas.removed(7, -4));
        var order = new ArrayList<Change>();
        deltas.drain((kind, x, y, z) -> {
            if (kind == LIGHT) {
                assertEquals(order.size() - 4, x);
                assertEquals(-10, y);
                assertEquals(-x, z);
            }
            order.add(kind);
        });
        assertEquals(List.of(UNLOAD, LOAD, DIRTY, URGENT), order.subList(0, 4));
        assertEquals(VISIBILITY, order.getLast());
        assertEquals(1029, order.size());
        assertFalse(deltas.pending());
        assertFalse(deltas.removed(-4, 7));
        deltas.drain((kind, x, y, z) -> fail("Replayed a delta"));
    }
}
