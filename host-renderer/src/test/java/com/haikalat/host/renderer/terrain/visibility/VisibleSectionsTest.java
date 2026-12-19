package com.haikalat.host.renderer.terrain.visibility;

import com.haikalat.host.renderer.diagnostics.Counters;
import com.haikalat.host.renderer.scene.Frustum;
import com.haikalat.host.renderer.terrain.Inputs;
import com.haikalat.host.renderer.terrain.mesh.SectionMesh;
import com.haikalat.host.renderer.terrain.section.SectionStore;
import com.haikalat.host.renderer.terrain.visibility.flood.SectionFlood;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class VisibleSectionsTest {
    @Test void connectivityFoldMatchesEveryCombinationOfEntranceFaces() {
        var random=new java.util.Random(20261218);
        for (int iteration=0;iteration<4096;iteration++) {
            long graph = iteration==0 ? 0 : iteration==1 ? SectionMesh.OPEN : random.nextLong() & SectionMesh.OPEN;
            for (int entrances=0;entrances<64;entrances++) {
                int expected=0;
                for (int i=0;i<6;i++) if ((entrances & 1<<i)!=0) expected |= (int)(graph>>>(6*i)) & 63;
                assertEquals(expected,VisibleSections.open(graph,entrances));
            }
        }
    }

    @Test void movingAcrossEitherHalfOfASectionRechecksFarLines() {
        var store = new SectionStore(m -> fail());
        var source = new Inputs() {
            @Override public boolean loaded(int x,int z) { return true; }
            @Override public long knownAir(int x,int z,int base,int count) { return -1L; }
        };
        var frustum = new Frustum();
        var counters = new Counters();
        var list = new VisibleSections(counters);
        for (double[] p : new double[][]{
                {-15.999, 0, 0, 1}, {-8.001, 7.999, 7.999, 1}, {-8, 7.999, 7.999, 2},
                {-.001, 8, 7.999, 3}, {-.001, 8, 8, 4}, {-.001, 8, 8.25, 4},
                {-8.25, 8, 8.25, 5}, {-8.5, 8, 8.25, 5}, {0, 8, 8.25, 6}}) {
            var f = Inputs.frame(p[0],p[1],p[2]);
            store.synchronize(f,source);
            frustum.update(f);
            list.update(store,f,frustum);
            assertEquals((int)p[3],counters.traversals);
        }
        assertEquals(0,counters.resumedTraversals);
    }

    @Test void unbuiltCellsCannotExposeTerrainBehindThem() {
        var store=new SectionStore(m -> fail());
        var source=new Inputs() { public boolean loaded(int x,int z) { return z==0 && x>=0 && x<=4; } };
        var f=Inputs.frame(4,4,4);
        var frustum=new Frustum();
        frustum.update(f);
        var list=new VisibleSections(new Counters());
        store.synchronize(f,source);
        list.update(store,f,frustum);
        assertEquals(2,list.size());
        store.publish(store.find(1,0,0),SectionMesh.EMPTY,null);
        assertTrue(list.update(store,f,frustum));
        assertEquals(3,list.size());
    }

    @Test void hiddenEditsWaitForAPathAndBlockedExitsDoNotRestartTheFlood() {
        var store = new SectionStore(m -> fail());
        var source = new Inputs() {
            @Override public boolean loaded(int x, int z) { return z == 0 && x >= 0 && x <= 3; }
        };
        var f = Inputs.frame(4, 4, 4);
        var frustum = new Frustum();
        frustum.update(f);
        var counts = new Counters();
        var list = new VisibleSections(counts);
        store.synchronize(f, source);
        list.update(store, f, frustum);
        assertEquals(2, list.size());
        // The wall can only exit back through its entrance. The next cell is not reached yet.
        var wall = store.find(1, 0, 0);
        store.connectivity(wall, 1L);
        store.connectivity(store.find(2, 0, 0), SectionMesh.OPEN);
        store.connectivity(store.find(0, 0, 0), SectionMesh.OPEN);
        assertFalse(list.current(store));
        assertFalse(list.update(store, f, frustum));
        assertTrue(list.current(store));
        assertEquals(2, counts.retainedRows);
        assertEquals(1, counts.traversals);
        store.connectivity(wall, SectionMesh.OPEN);
        assertTrue(list.update(store, f, frustum));
        assertEquals(4, list.size());
        assertEquals(2, counts.traversals);
    }

    @Test void aWallBlocksOnlyDisconnectedFaces() {
        var occupied=new int[256];
        Arrays.fill(occupied,1<<8);
        var flood=new SectionFlood();
        long mask=flood.resolve(occupied.clone());
        assertEquals(0,mask & 2); // west cannot reach east
        assertEquals(0,mask & (1L<<6));
        assertEquals(4,mask & 4);
        occupied[64]=0;
        assertEquals(SectionMesh.OPEN,flood.resolve(occupied));
        assertEquals(0,flood.resolve(occupied));
    }

    @Test void closedTunnelCullsFarCellsButKeepsLocalAndGlobalEntitySetsDistinct() {
        var store=new SectionStore(m -> fail());
        var source=new Inputs() {
            public boolean loaded(int x,int z) { return x>=0 && x<=3 && z==0; }
            public long knownAir(int x,int z,int bottom,int count) { return 1; }
        };
        var f=Inputs.frame(4,5,6);
        var frustum=new Frustum();
        frustum.update(f);
        store.synchronize(f,source);
        var counts=new Counters();
        var list=new VisibleSections(counts);
        assertTrue(list.update(store,f,frustum));
        assertEquals(4,list.size());
        assertFalse(list.update(store,f,frustum));
        assertEquals(1,counts.traversals);
        var wall=store.find(1,0,0);
        var hidden=store.find(2,0,0);
        store.publish(wall,new SectionMesh(SectionMesh.EMPTY.layers(),0,new long[]{1},new long[0],0),null);
        store.publish(hidden,new SectionMesh(SectionMesh.EMPTY.layers(),SectionMesh.OPEN,new long[]{2},new long[]{3},0),null);
        assertTrue(list.update(store,f,frustum));
        assertEquals(2,list.size());
        assertEquals(-1,hidden.row);
        var values=new java.util.ArrayList<Long>();
        list.blockEntities(values::add);
        store.globalEntities(values::add);
        assertEquals(java.util.List.of(1L,3L),values);
        // A metadata-only replacement leaves every traversal and visible row unchanged.
        store.publish(wall,new SectionMesh(SectionMesh.EMPTY.layers(),0,new long[]{7},new long[0],0),null);
        assertFalse(list.update(store,f,frustum));
        values.clear();
        list.blockEntities(values::add);
        assertEquals(java.util.List.of(7L),values);
        store.publish(wall,SectionMesh.EMPTY,null);
        assertTrue(list.update(store,f,frustum));
        assertEquals(4,list.size());
    }
}
