package com.haikalat.host.renderer.terrain.visibility;

import com.haikalat.host.renderer.api.input.FrameInput;
import com.haikalat.host.renderer.diagnostics.Counters;
import com.haikalat.host.renderer.scene.Frustum;
import com.haikalat.host.renderer.terrain.Inputs;
import com.haikalat.host.renderer.terrain.mesh.SectionMesh;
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
