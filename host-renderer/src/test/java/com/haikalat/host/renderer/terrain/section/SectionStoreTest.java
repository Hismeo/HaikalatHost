package com.haikalat.host.renderer.terrain.section;

import com.haikalat.host.renderer.terrain.Inputs;
import com.haikalat.host.renderer.terrain.mesh.SectionMesh;
import com.haikalat.host.renderer.api.input.Cell;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SectionStoreTest {
    private final Inputs source = new Inputs();
    private final SectionStore store = new SectionStore(slice -> fail("Unexpected GPU data"));
    private final Section first;

    @Test void overlappingLightNotificationsMergeOnlyUntilTheNextCapture() {
        var visits=new ArrayList<Section>();
        var stats=new com.haikalat.host.renderer.diagnostics.Counters();
        var light=new LightUpdates(store,visits::add,stats);
        for (int y:new int[]{1,2,0,1}) light.changed(0,y,0,null);
        assertEquals(5,stats.lightRows);
        assertEquals(java.util.List.of(first),visits);
        light.changed(1,0,0,null);
        light.changed(1,0,0,source);
        light.changed(1,0,0,null);
        assertEquals(4,visits.size());
        assertEquals(7,stats.lightRegions);
    }

    SectionStoreTest() {
        assertTrue(store.synchronize(Inputs.frame(.5,1,0),source));
        first=store.find(0,0,0);
    }

    @Test void negativeCoordinatesAndPackingPreserveChunkBoundaries() {
        assertEquals(-1,Inputs.frame(-.01,0,0).sectionX());
        assertEquals(-2,Inputs.frame(0,0,-16.01).sectionZ());
        assertEquals(-1L,Cell.block(-1,-1,-1));
        assertEquals(-1L,Cell.section(-1,-1,-1));
        assertNotEquals(Cell.column(-1,0),Cell.column(0,-1));
        for (int i=0;i<Cell.COUNT;i++) assertEquals(i,Cell.index(Cell.x(i),Cell.y(i),Cell.z(i)));
    }

    @Test void queriesSeeOnlyCompletedColumnChangesIncludingSameCoordinateReload() {
        var report = store.queries();
        store.publish(first, SectionMesh.EMPTY, null);
        assertFalse(report.compiled(0, 0, 0));
        report.publish();
        assertTrue(report.compiled(0, 0, 0));
        assertFalse(report.visible(0, 0, 0));
        first.select(7);
        assertFalse(report.visible(0, 0, 0));
        report.publish();
        assertTrue(report.visible(0, 0, 0));
        store.unload(0, 0);
        assertFalse(report.compiled(0, 0, 0));
        assertFalse(report.visible(0, 0, 0));
        store.loaded(0, 0);
        store.synchronize(Inputs.frame(0, 0, 0), source);
        var replacement = store.find(0, 0, 0);
        assertNotSame(first, replacement);
        store.publish(replacement, SectionMesh.EMPTY, null);
        assertFalse(report.compiled(0, 0, 0));
        report.publish();
        assertTrue(report.compiled(0, 0, 0));
        assertFalse(report.visible(0, 0, 0));
        store.clear();
        report.publish();
        assertFalse(report.compiled(0, 0, 0));
    }

    @Test void sameColumnDoesNotRebuildStoreOrReplaceSection() {
        assertFalse(store.synchronize(Inputs.frame(15,0,12),source));
        assertSame(first,store.find(0,0,0));
        assertNull(store.find(0,-1,0));
        assertEquals(1,store.size());
    }

    @Test void unloadAndReloadBreaksWorkerIdentityEvenAtSameCoordinates() {
        long ticket=first.inFlight=first.revision;
        assertTrue(first.current(ticket));
        store.unload(0,0);
        assertFalse(first.current(ticket));
        assertEquals(0,store.size());
        store.loaded(0,0);
        store.synchronize(Inputs.frame(0,0,0),source);
        assertNotSame(first,store.find(0,0,0));
    }

    @Test void movingTheWindowPreservesOverlapsAndNeverAliasesAnUnloadedCoordinate() {
        var all = new Inputs() { public boolean loaded(int x,int z) { return true; } };
        store.synchronize(Inputs.frame(-17,1,-30), all);
        assertSame(first, store.find(0,0,0));
        var near = store.find(-5,0,-4);
        store.synchronize(Inputs.frame(-125,1,-50), all);
        assertSame(near, store.find(-5,0,-4));
        assertNull(store.find(0,0,0));
        assertFalse(first.alive);
        store.unload(8,-5);
        assertSame(near, store.find(-5,0,-4));
        store.synchronize(Inputs.frame(1,1,1), all);
        assertNotSame(first, store.find(0,0,0));
        store.clear();
        assertNull(store.find(0,0,0));
    }

    @Test void duplicateMarksCoalesceButCancelAStartedBuild() {
        long before=first.revision;
        first.mark(false,10);
        assertEquals(before,first.revision);
        first.inFlight=before;
        first.mark(true,20);
        first.mark(false,30);
        assertFalse(first.current(before));
        assertTrue(first.urgent);
        assertEquals(before+1,first.revision);
    }

    @Test void globalEntitiesFollowPublicationAndRemovalIndependentlyOfVisibility() {
        var mesh=new SectionMesh(SectionMesh.EMPTY.layers(),0,new long[]{3L},new long[]{7L},0);
        var seen=new ArrayList<Long>();
        store.publish(first,mesh,null);
        assertTrue(first.compiled);
        assertFalse(first.dirty);
        assertEquals(-1,first.row);
        store.globalEntities(seen::add);
        assertEquals(java.util.List.of(7L),seen);
        long old=first.publication;
        store.publish(first,SectionMesh.EMPTY,null);
        assertTrue(first.publication>old);
        store.globalEntities(x -> fail());
        store.publish(first,mesh,null);
        store.clear();
        store.globalEntities(x -> fail());
    }
}
