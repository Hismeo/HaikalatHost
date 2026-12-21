package com.haikalat.host.renderer.terrain.visibility;

import com.haikalat.host.renderer.api.input.Cell.Face;
import com.haikalat.host.renderer.api.input.FrameInput;
import com.haikalat.host.renderer.diagnostics.Counters;
import com.haikalat.host.renderer.scene.Frustum;
import com.haikalat.host.renderer.terrain.Inputs;
import com.haikalat.host.renderer.terrain.mesh.SectionMesh;
import com.haikalat.host.renderer.terrain.section.Section;
import com.haikalat.host.renderer.terrain.section.SectionStore;
import java.util.Random;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ResumedTraversalTest {
    private static final Inputs WORLD = new Inputs() {
        @Override public boolean loaded(int x,int z) { return true; }
        @Override public long knownAir(int x,int z,int base,int count) { return -1L; }
    };
    private static final class View {
        final Counters counters = new Counters();
        final SectionStore store = new SectionStore(s -> fail());
        final VisibleSections list = new VisibleSections(counters);
        final Frustum frustum = new Frustum();

        void change(int x, int y, int z, long mask) {
            var s = store.find(x,y,z);
            if (s == null) return;
            long[] local = mask==0 ? SectionMesh.NO_ENTITIES : new long[]{
                    com.haikalat.host.renderer.api.input.Cell.section(x,y,z)};
            var mesh = new SectionMesh(SectionMesh.EMPTY.layers(),mask,local,SectionMesh.NO_ENTITIES,0);
            store.publish(s,mesh,null);
        }

        void update(FrameInput frame) {
            frustum.update(frame);
            list.update(store,frame,frustum);
            assertTrue(list.current(store));
        }
    }

    @Test void frustumPrefixUsesSelectedRowsAcrossMultiplePrepares() {
        var hot = new View();
        var reference = new View();
        var frame = Inputs.frame(5,5,5);
        var old = new java.util.ArrayList<Section>();
        boolean extended=false, shortened=false;
        for (var v : new View[]{hot,reference}) v.store.synchronize(frame,WORLD);
        for (int edge : new int[]{43,27,28,60,27,26,12,28,43,59,11}) {
            // The traversal includes invisible cells to the left of the camera.
            // A sky callback can change the right plane again before consumption.
            var intermediate = frame.refresh(frame.view(),new Matrix4f().ortho(-2,edge+3,-24,24,-64,64),frame.rotation());
            hot.frustum.update(intermediate);
            hot.list.prepare(hot.store,intermediate,hot.frustum);
            var next = frame.refresh(frame.view(),new Matrix4f().ortho(-2,edge,-24,24,-64,64),frame.rotation());
            reference.list.invalidate();
            reference.update(next);
            hot.update(next);
            assertEquals(reference.list.size(),hot.list.size());
            int kept=0;
            while (kept<old.size() && kept<hot.list.size() && hot.list.get(kept)==old.get(kept)) kept++;
            boolean changed=kept<old.size() || kept<hot.list.size();
            assertEquals(changed ? kept : Integer.MAX_VALUE,hot.list.takeChangedRows());
            if (kept>0 && old.size()<hot.list.size()) extended=true;
            if (kept>0 && old.size()>hot.list.size()) shortened=true;
            old.clear();
            for (int i=0;i<reference.list.size();i++) {
                var s=reference.list.get(i);
                assertSame(hot.store.find(s.x,s.y,s.z),hot.list.get(i));
                assertEquals(i,hot.list.get(i).row);
                old.add(hot.list.get(i));
            }
        }
        assertTrue(extended && shortened);
        assertEquals(1,hot.counters.traversals);
    }

    @Test void movingWaterSweepFollowsIdentitiesAndResumesAtRest() {
        var v=new View();
        var frame=Inputs.frame(2,2,2);
        v.store.synchronize(frame,WORLD);
        v.update(frame);
        var visible=new java.util.ArrayList<Section>();
        for (int i=0;i<v.list.size();i++) visible.add(v.list.get(i));
        assertTrue(visible.size()>TranslucentRows.MAX_ROWS);
        var layer=new java.util.BitSet();
        layer.set(0,visible.size());
        var rows=new TranslucentRows(visible,layer);
        var untouched=new java.util.HashSet<>(visible);
        visible.forEach(s->rows.set(s,true));
        for (int step=0;step<6;step++) {
            java.util.Collections.rotate(visible,3);
            visible.forEach(s->rows.set(s,true));
            rows.begin(true);
            var visited=new java.util.HashSet<Section>();
            for (var s=rows.next();s!=null;s=rows.next()) {
                assertTrue(visited.add(s));
                assertTrue(rows.reserve(s,6));
                rows.complete(s);
                untouched.remove(s);
            }
            assertEquals(TranslucentRows.MAX_ROWS,visited.size());
            assertTrue(visited.containsAll(visible.subList(0,8)));
        }
        assertTrue(untouched.isEmpty());
        var old=visible.removeFirst();
        rows.set(old,false);
        rows.begin(false);
        while (!rows.drained()) {
            for (var s=rows.next();s!=null;s=rows.next()) {
                assertNotSame(old,s);
                rows.complete(s);
            }
            rows.begin(false);
        }
        assertNull(rows.next());
    }

    @Test void turningAtTheSameEyeFinishesTheCurrentSweepOnce() {
        var view = new View();
        var frame = Inputs.frame(2,2,2);
        view.store.synchronize(frame,WORLD);
        view.update(frame);
        var visible = new java.util.ArrayList<Section>();
        for (int i=0; i<view.list.size(); i++) visible.add(view.list.get(i));
        var layer = new java.util.BitSet();
        layer.set(0,visible.size());
        var rows = new TranslucentRows(visible,layer);
        visible.forEach(rows::published);
        assertTrue(visible.size()>TranslucentRows.MAX_ROWS);
        var seen = new java.util.HashSet<Section>();
        for (int step=0; step*TranslucentRows.MAX_ROWS<visible.size(); step++) {
            java.util.Collections.rotate(visible,3);
            visible.forEach(s -> rows.set(s,true));
            rows.begin(frame);
            int visited=0;
            for (var s=rows.next(); s!=null; s=rows.next()) {
                assertTrue(seen.add(s));
                rows.complete(s);
                visited++;
            }
            assertTrue(visited<=TranslucentRows.MAX_ROWS);
        }
        assertEquals(visible.size(),seen.size());
        rows.begin(frame);
        assertTrue(rows.drained());
        assertNull(rows.next());
        // Turning while walking must not invalidate every surviving row for each
        // sub-block step. A section that comes back still gets its own check.
        for (int i=1;i<=8;i++) {
            java.util.Collections.rotate(visible,3);
            var returning=visible.getFirst();
            if (i==4) {
                rows.set(returning,false);
                rows.set(returning,true);
            }
            rows.begin(Inputs.frame(2+i*.125,2,2));
            if (i==4) {
                assertSame(returning,rows.next());
                rows.complete(returning);
            }
            assertNull(rows.next());
            assertTrue(rows.drained());
        }
        rows.begin(Inputs.frame(3.125,2,2));
        assertNotNull(rows.next());
    }

    @Test void waterThatReturnsAfterAMoveSharesTheBudgetAndSurvivesRetries() {
        var view = new View();
        var frame=Inputs.frame(2,2,2);
        view.store.synchronize(frame,WORLD);
        view.update(frame);
        var visible=new java.util.ArrayList<Section>();
        var layer=new java.util.BitSet();
        var rows=new TranslucentRows(visible,layer);
        rows.begin(frame);
        // These rows missed the camera move. Only the newly installed mesh is current.
        var moved=Inputs.frame(34,2,2);
        rows.begin(moved);
        for (int i=0; i<view.list.size(); i++) {
            var s=view.list.get(i);
            visible.add(s);
            rows.set(s,true);
        }
        layer.set(0,visible.size());
        rows.published(visible.getFirst());
        rows.set(visible.removeLast(),false);
        layer.clear(visible.size());
        var expected=new java.util.HashSet<>(visible);
        expected.remove(visible.getFirst());
        assertTrue(expected.size()>TranslucentRows.MAX_ROWS);
        rows.begin(moved);
        var first=rows.next();
        assertSame(visible.get(1), first);
        assertTrue(rows.reserve(first,6));
        // Simulate a failed upload before completion.
        rows.begin(moved);
        assertSame(first,rows.next());
        assertTrue(rows.reserve(first,TranslucentRows.MAX_INDICES+6));
        rows.complete(first);
        expected.remove(first);
        var second=rows.next();
        assertFalse(rows.reserve(second,6));
        rows.begin(moved);
        assertSame(second,rows.next());
        for (int step=0; !rows.drained() && step<visible.size(); step++) {
            int visited=0;
            for (var s=rows.next(); s!=null; s=rows.next()) {
                assertTrue(expected.remove(s));
                assertTrue(rows.reserve(s,6));
                rows.complete(s);
                visited++;
            }
            assertTrue(visited>0 && visited<=TranslucentRows.MAX_ROWS);
            rows.begin(moved);
        }
        assertTrue(expected.isEmpty());
        assertTrue(rows.drained());
    }

    @Test void waterBudgetPreservesTheNextOversizedRowAndRetriesFailedWrites() {
        var v=new View();
        v.store.synchronize(Inputs.frame(0,0,0),WORLD);
        var list=java.util.List.of(v.store.find(0,0,0),v.store.find(1,0,0),v.store.find(0,0,1));
        var rows=new TranslucentRows(list,new java.util.BitSet());
        list.forEach(s->rows.set(s,true));
        rows.begin(true);
        assertTrue(rows.reserve(rows.next(),6));
        rows.complete(list.getFirst());
        assertFalse(rows.reserve(rows.next(),TranslucentRows.MAX_INDICES+6));
        rows.begin(false);
        assertSame(list.get(1),rows.next());
        assertTrue(rows.reserve(rows.next(),TranslucentRows.MAX_INDICES+6));
        // Simulate an exception before completion. The first row must still be retried.
        rows.begin(true);
        assertSame(list.get(1),rows.next());
        assertTrue(rows.reserve(rows.next(),TranslucentRows.MAX_INDICES+6));
        rows.complete(list.get(1));
        assertFalse(rows.reserve(rows.next(),6));
        rows.begin(false);
        assertSame(list.get(2),rows.next());
    }

    @Test void omittedColumnsCannotChangeSightLinesOrderOrEntrancesAfterTurning() {
        var clipped = new View();
        var whole = new View();
        var random = new Random(86107);
        var broad = new Matrix4f().ortho(-2048,2048,-2048,2048,-2048,2048);
        for (int i=0; i<120; i++) {
            double x = -48+(i/24)*16 + i%5*.125;
            double y = i>=100 && i<105 ? 305.5 : 79.875;
            boolean smart = i<90 || i>=94;
            var turn = new Matrix4f().rotateX((i%7-3)*.24f).rotateY(i*.53f);
            var narrow = new Matrix4f().perspective(1.2f,16f/9,.05f,768);
            var f = new FrameInput(x,y,-32,0,0,192,12,-4,12,smart,
                    turn,narrow,new Quaternionf(),1,2,true,false);
            var reference = f.refresh(new Matrix4f(),broad,f.rotation());
            if (i==73 || i==77) {
                for (var v : new View[]{clipped,whole}) {
                    if (i==73) v.store.unload(f.sectionX(),f.sectionZ());
                    else v.store.loaded(f.sectionX(),f.sectionZ());
                }
            }
            clipped.store.synchronize(f,WORLD);
            whole.store.synchronize(reference,WORLD);
            for (int n=0; n<18; n++) {
                int sx=f.sectionX()+random.nextInt(-12,13), sy=random.nextInt(-4,12);
                int sz=f.sectionZ()+random.nextInt(-12,13);
                long mask = n%3==0 ? 0 : random.nextLong() & SectionMesh.OPEN;
                whole.change(sx,sy,sz,mask);
                clipped.change(sx,sy,sz,mask);
            }
            whole.list.invalidate();
            whole.update(reference);
            clipped.update(f);
            int rows=0;
            for (int j=0; j<whole.list.size(); j++) {
                Section s = whole.list.get(j);
                if (!clipped.frustum.section(s.x,s.y,s.z)) continue;
                Section actual = clipped.list.get(rows++);
                assertSame(clipped.store.find(s.x,s.y,s.z),actual);
                assertEquals(s.entrances,actual.entrances);
                assertEquals(s.blockedDirections,actual.blockedDirections);
            }
            assertEquals(rows,clipped.list.size(),"Frame "+i);
        }
    }

    @Test void forwardCameraSkipsTheRearAndCanImmediatelyTurnAround() {
        var v = new View();
        var f = new FrameInput(0,64,0,0,0,256,16,-4,16,true,
                new Matrix4f(),new Matrix4f().perspective(1.2f,16f/9,.05f,768),new Quaternionf(),1,2,true,false);
        v.store.synchronize(f,WORLD);
        v.update(f);
        long start = v.counters.expandedRows;
        assertTrue(v.store.find(0,4,8).row<0);
        v.update(f.refresh(new Matrix4f().rotateY((float)Math.PI),f.projection(),f.rotation()));
        assertTrue(v.store.find(0,4,8).row>=0);
        long after = v.counters.expandedRows;
        v.update(f.refresh(f.view(),new Matrix4f().ortho(-512,512,-512,512,-512,512),f.rotation()));
        assertTrue(start < (after-start)*.7);
        assertEquals(after,v.counters.expandedRows);
    }

    @Test void preparingBeforeSkyLeavesRowsIntactAndReusesTheTraversal() {
        var v = new View();
        var first = Inputs.frame(0, 0, 0);
        v.store.synchronize(first, WORLD);
        v.update(first);
        int size = v.list.size();
        var root = v.list.get(0);
        var next = Inputs.frame(16, 0, 0);
        v.store.synchronize(next, WORLD);
        v.frustum.update(next);
        v.list.prepare(v.store, next, v.frustum);
        assertEquals(size, v.list.size());
        assertSame(root, v.list.get(0));
        assertEquals(0, root.row);
        assertFalse(v.list.current(v.store));
        long traversals = v.counters.traversals;
        v.update(next);
        assertEquals(traversals, v.counters.traversals);
        assertSame(v.store.find(1, 0, 0), v.list.get(0));
        assertTrue(root.row > 0);
        assertSame(root, v.list.get(root.row));
    }

    @Test void neighborLookupsMatchTheStoreAcrossViewEdgesAndUnloads() {
        var v = new View();
        var faces = Face.values();
        for (int eye = -3; eye <= 3; eye++) {
            var f = Inputs.frame(16*eye,1,-1);
            v.store.synchronize(f,WORLD);
            v.store.unload(eye+1,-1);
            for (int z=f.sectionZ()-f.radius();z<=f.sectionZ()+f.radius();z++) {
                for (int x=eye-f.radius();x<=eye+f.radius();x++) {
                    for (int y=f.minSection();y<f.maxSection();y++) {
                        var s = v.store.find(x,y,z);
                        if (s == null) continue;
                        for (var face : faces) {
                            assertSame(v.store.find(x+face.x,y+face.y,z+face.z),s.adjacent(face));
                        }
                    }
                }
            }
        }
    }

    @Test void reloadingAColumnUnlinksEveryOldWorkerTicketAndReconnectsEveryHeight() {
        var store = new SectionStore(s -> fail());
        var view = new FrameInput(0,0,0,0,0,48,3,-2,3,true,new Matrix4f(),
                new Matrix4f(),new Quaternionf(),2,3,true,false);
        store.synchronize(view,WORLD);
        var old = new Section[5];
        for (int i = 0; i < old.length; i++) old[i] = store.find(0,i-2,0);
        for (int repeat = 0; repeat < 2; repeat++) {
            store.unload(0,0);
            for (var dead : old) {
                assertFalse(dead.alive);
                for (var face : Face.values()) assertNull(dead.adjacent(face));
                assertNull(store.find(-1,dead.y,0).adjacent(Face.EAST));
            }
            store.loaded(0,0);
            assertTrue(store.synchronize(view,WORLD));
            for (int i = 0; i < old.length; i++) {
                var s = store.find(0,i-2,0);
                assertNotSame(old[i],s);
                for (var face : Face.values()) {
                    var neighbor = s.adjacent(face);
                    assertSame(store.find(face.x,s.y+face.y,face.z),neighbor);
                    if (neighbor != null) assertSame(s,neighbor.adjacent(Face.values()[face.ordinal() ^ 1]));
                }
                old[i] = s;
            }
        }
    }

    @Test void sectionTestsFollowTheViewAndSurviveConnectivityOnlyEdits() {
        var v = new View();
        var frame = Inputs.frame(0,1,0);
        v.store.synchronize(frame,WORLD);
        v.update(frame);
        var eye = v.store.find(0,0,0);
        int stamp = eye.frustumStamp;
        assertNotEquals(0, stamp);
        v.list.invalidate();
        v.update(frame);
        assertEquals(stamp, eye.frustumStamp);
        v.update(frame.refresh(new Matrix4f().rotateY(1),frame.projection(),frame.rotation()));
        assertNotEquals(stamp, eye.frustumStamp);
    }

    @Test void skyEditsAndAbortedViewsMatchFreshSelectionIncludingDepartingRows() {
        var early = new View();
        var reference = new View();
        var live = new java.util.ArrayList<Section>();
        for (int step = 0; step < 40; step++) {
            var f = Inputs.frame(16 * (step % 8 - 4), 1, -2);
            early.store.synchronize(f, WORLD);
            reference.store.synchronize(f, WORLD);
            early.frustum.update(f);
            early.list.prepare(early.store, f, early.frustum);
            if (step % 7 == 3) continue;
            int x = f.sectionX(), z = f.sectionZ();
            if ((step & 1) == 0) {
                early.change(x + 1, 0, z, 0);
                reference.change(x + 1, 0, z, 0);
            }
            if (step % 3 == 1) {
                early.store.unload(x - 1, z);
                reference.store.unload(x - 1, z);
            }
            var next = f.refresh(new Matrix4f().rotateY(step * .6f),
                    new Matrix4f().perspective(1.25f, 1.6f, .1f, 256), f.rotation());
            reference.list.invalidate();
            reference.update(next);
            early.update(next);
            assertEquals(reference.list.size(), early.list.size());
            for (var old : live) {
                if (old.row >= 0) assertSame(old, early.list.get(old.row));
            }
            live.clear();
            for (int i = 0; i < early.list.size(); i++) {
                var expected = reference.list.get(i);
                var actual = early.list.get(i);
                assertSame(early.store.find(expected.x, expected.y, expected.z), actual);
                assertEquals(i, actual.row);
                live.add(actual);
            }
        }
    }

    @Test void retainedRowsMatchFullTraversalDuringEditsColumnReplacementAndCameraMotion() {
        var hot = new View();
        var full = new View();
        var random = new Random(95561);
        for (int i=0; i<192; i++) {
            boolean smart = i<150 || i>=166;
            double x=16*(i/48-2)+(i/16%3)*.375;
            double y=i>=136 && i<146 ? 200.0 : i>=80 && i<96 ? -5.25 : 31.75;
            int radius = i>=176 ? 6 : 8;
            Matrix4f projection = (i%13<6) ?
                    new Matrix4f().ortho(-512,512,-512,512,-512,512) :
                    new Matrix4f().perspective(1.2f,16f/9,.05f,512);
            var frame = new FrameInput(x,y,-17.0,0,0,128,radius,-3,7,smart,
                    new Matrix4f().rotateY((i/7)*.25f),projection,new Quaternionf(),1,2,true,false);
            int cx=frame.sectionX(), cz=frame.sectionZ();
            if (i%11==1 || i%11==2) {
                int col=(i%11==1 ? 5 : -5)+cx;
                hot.store.unload(col,cz);
                full.store.unload(col,cz);
                int back=(i%11==1 ? -5 : 5)+cx;
                hot.store.loaded(back,cz);
                full.store.loaded(back,cz);
            }
            if (i==29 || i==32) {
                if (i==29) {
                    hot.store.unload(cx,cz);
                    full.store.unload(cx,cz);
                } else {
                    hot.store.loaded(cx,cz);
                    full.store.loaded(cx,cz);
                }
            }
            hot.store.synchronize(frame,WORLD);
            full.store.synchronize(frame,WORLD);
            for (int edit=0; edit<4; edit++) {
                int sx=cx+random.nextInt(-radius,radius+1), sy=random.nextInt(-3,7);
                int sz=cz+random.nextInt(-radius,radius+1);
                long graph=edit==0 ? 0 : random.nextLong() & SectionMesh.OPEN;
                hot.change(sx,sy,sz,graph);
                full.change(sx,sy,sz,graph);
            }
            full.list.invalidate();
            full.update(frame);
            hot.update(frame);
            assertEquals(full.list.size(),hot.list.size(),"Visibility count at frame "+i);
            var indexed = new java.util.ArrayList<Long>();
            var fromRows = new java.util.ArrayList<Long>();
            hot.list.blockEntities(indexed::add);
            for (int j=0;j<full.list.size();j++) {
                var expected = full.list.get(j);
                var actual = hot.list.get(j);
                for (long id : expected.local) fromRows.add(id);
                if (expected.x!=actual.x || expected.y!=actual.y || expected.z!=actual.z
                        || expected.entrances!=actual.entrances || expected.blockedDirections!=actual.blockedDirections
                        || actual.row!=j) fail("Frame "+i+", row "+j+" differs from the full traversal");
            }
            assertEquals(fromRows,indexed,"Block entity rows at frame "+i);
        }
        assertTrue(hot.counters.resumedTraversals>96);
        assertTrue(hot.counters.retainedRows>0);
        assertEquals(full.counters.expandedRows,hot.counters.expandedRows+hot.counters.retainedRows);
        assertEquals(0,full.counters.resumedTraversals);
    }
}
