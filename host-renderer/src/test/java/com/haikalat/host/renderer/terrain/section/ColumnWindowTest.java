package com.haikalat.host.renderer.terrain.section;

import com.haikalat.host.renderer.api.input.Cell;
import com.haikalat.host.renderer.api.input.FrameInput;
import com.haikalat.host.renderer.api.input.SectionInput.ColumnWindow;
import com.haikalat.host.renderer.terrain.Inputs;
import com.haikalat.host.renderer.terrain.mesh.SectionMesh;
import org.junit.jupiter.api.Test;

import java.util.HashSet;

import static org.junit.jupiter.api.Assertions.*;

class ColumnWindowTest {
    private static class Source extends Inputs {
        final HashSet<Long> absent = new HashSet<>();
        ColumnWindow window = new ColumnWindow(0,0,19,new ColumnWindow.Storage());
        int probes;
        void center(int x,int z) {
            window = new ColumnWindow(x,z,window.radius(),window.storage());
            probes = 0;
        }
        @Override public ColumnWindow columnWindow() { return window; }
        @Override public boolean loaded(int x, int z) {
            probes++;
            return window.covers(x,z,0) && !absent.contains(Cell.column(x,z));
        }
    }

    private final Source source = new Source();
    private final SectionStore store = new SectionStore(mesh -> fail("Unexpected GPU data"));

    private static FrameInput view(int x,int z,int radius) {
        var f=Inputs.frame(x*16+.5,0,z*16+.5);
        return new FrameInput(f.x(),f.y(),f.z(),0,0,16*radius,radius,0,2,true,
                f.view(),f.projection(),f.rotation(),2,3,true,false);
    }

    @Test void oneStepProbesOnlyIncomingStripsAndRetainsTwoColumnsOfPadding() {
        store.synchronize(view(0,0,16),source);
        var trailing=store.find(-16,0,0);
        source.center(1,0);
        store.synchronize(view(1,0,16),source);
        assertEquals(33,source.probes);
        source.center(2,-1);
        store.synchronize(view(2,-1,16),source);
        assertEquals(65,source.probes);
        assertSame(trailing,store.find(-16,0,0));
        source.center(3,-1);
        store.synchronize(view(3,-1,16),source);
        assertFalse(trailing.alive);
        assertNull(store.find(-16,0,0));
        source.center(2,-1);
        store.synchronize(view(2,-1,16),source);
        assertEquals(0,source.probes);
        assertFalse(store.synchronize(view(2,-1,16),source));
        assertEquals(0,source.probes);
    }

    @Test void movingOnlyTheQueryRangeCanRemoveAndRestoreAnOverlappingColumn() {
        var frame=view(0,0,16);
        store.synchronize(frame,source);
        var old=store.find(-16,0,0);
        source.center(4,0);
        assertTrue(store.synchronize(frame,source));
        assertFalse(old.alive);
        assertNull(store.find(-16,0,0));
        source.center(0,0);
        assertTrue(store.synchronize(frame,source));
        assertNotNull(store.find(-16,0,0));
        assertNotSame(old,store.find(-16,0,0));
    }

    @Test void loadWithoutUnloadOrReplacementStorageNeverReusesOldTickets() {
        var frame=view(0,0,4);
        store.synchronize(frame,source);
        var old=store.find(1,0,2);
        store.publish(old,SectionMesh.EMPTY,null);
        store.queries().publish();
        long ticket=old.inFlight=old.revision;
        assertTrue(store.loaded(1,2));
        assertFalse(old.current(ticket));
        assertFalse(store.queries().compiled(1,0,2));
        store.synchronize(frame,source);
        var fresh=store.find(1,0,2);
        assertNotSame(old,fresh);
        source.window=new ColumnWindow(0,0,19,new ColumnWindow.Storage());
        assertTrue(store.synchronize(frame,source));
        assertFalse(fresh.alive);
        assertNotSame(fresh,store.find(1,0,2));
    }

    @Test void cacheSlotCollisionOutsideTheOldWindowForcesReconciliation() {
        var frame=view(0,0,4);
        store.synchronize(frame,source);
        var old=store.find(-1,0,0);
        source.absent.add(Cell.column(-1,0));
        // The source temporarily moved 39 columns, replaced the old slot, then
        // returned to its previous center before the next renderer frame.
        store.loaded(38,0);
        store.unload(38,0);
        assertTrue(store.synchronize(frame,source));
        assertFalse(old.alive);
        assertNull(store.find(-1,0,0));
    }

    @Test void negativeCoordinatesWrapsGapsAndTeleportsMatchFullRefresh() {
        var reference=new SectionStore(mesh -> fail("Unexpected GPU data"));
        var full=new Inputs() {
            @Override public boolean loaded(int x,int z) { return source.loaded(x,z); }
        };
        for (int i=-40; i<=40; i++) {
            int x=i==38 ? 120 : i, z=Math.floorDiv(i,3);
            int radius=i<25 ? 4 : 7;
            var frame=view(x,z,radius);
            source.center(x,z);
            source.absent.add(Cell.column(x,z+1));
            store.unload(x,z+1);
            reference.unload(x,z+1);
            if (source.absent.remove(Cell.column(x-1,z+1))) {
                store.loaded(x-1,z+1);
                reference.loaded(x-1,z+1);
            }
            store.synchronize(frame,source);
            reference.synchronize(frame,full);
            assertEquals(reference.size(),store.size());
            for (int a=x-radius-3;a<=x+radius+3;a++) for (int b=z-radius-3;b<=z+radius+3;b++) {
                var s=store.find(a,0,b);
                assertEquals(reference.find(a,0,b)==null,s==null);
                if (s==null) continue;
                assertSame(store.find(a-1,0,b),s.adjacent(Cell.Face.WEST));
                assertSame(store.find(a+1,0,b),s.adjacent(Cell.Face.EAST));
                assertSame(store.find(a,0,b-1),s.adjacent(Cell.Face.NORTH));
                assertSame(store.find(a,0,b+1),s.adjacent(Cell.Face.SOUTH));
                assertSame(store.find(a,1,b),s.adjacent(Cell.Face.UP));
                assertNull(store.find(a+64,0,b));
                store.unload(a+64,b);
                assertTrue(s.alive);
            }
        }
    }
}
