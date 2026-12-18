package com.haikalat.check.benchmark;

import com.haikalat.benchmark.api.BenchmarkPreset;
import com.haikalat.host.renderer.api.input.Cell;
import com.haikalat.host.renderer.api.input.FrameInput;
import com.haikalat.host.renderer.api.input.SectionInput;
import com.haikalat.host.renderer.diagnostics.Counters;
import com.haikalat.host.renderer.scene.Frustum;
import com.haikalat.host.renderer.terrain.mesh.SectionMesh;
import com.haikalat.host.renderer.terrain.section.SectionStore;
import com.haikalat.host.renderer.terrain.visibility.VisibleSections;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.BitSet;
import java.util.List;
import org.joml.Matrix4f;
import org.joml.Quaternionf;

/**
 * HKS1 supplies voxel masks without coordinates. Lay them below an open sky.
 * A 24-frame route either forces new traversals or publishes changes in five cells per frame.
 * This measures no uploads, network traffic, capture or mesh building.
 */
public final class WalkPreset implements BenchmarkPreset.WithInput {
    @Override public String id() { return "host-walk"; }

    @Override public List<String> variants() { return List.of("default", "updates"); }

    @Override public Workload open(String variant, InputStream input) throws IOException {
        if (!variants().contains(variant)) throw new IllegalArgumentException(variant);
        return new Walk(new DataInputStream(input), variant.equals("updates"));
    }

    private static final class Walk implements Workload, SectionInput {
        private final FrameInput[] views = new FrameInput[24];
        private final SectionStore store = new SectionStore(s -> { throw new AssertionError(); });
        private final Frustum frustum = new Frustum();
        private final VisibleSections visible = new VisibleSections(new Counters());
        private static final SectionMesh CLOSED = new SectionMesh(SectionMesh.EMPTY.layers(),0,
                SectionMesh.NO_ENTITIES,SectionMesh.NO_ENTITIES,0);
        private final boolean updates;
        private final long expected;

        Walk(DataInputStream in, boolean updates) throws IOException {
            this.updates = updates;
            var projection = new Matrix4f().perspective((float)Math.toRadians(70),16f/9,.05f,1024);
            var view = new Matrix4f().rotateX(.48f).rotateY((float)Math.PI/2);
            for (int i=0; i<views.length; i++) {
                views[i] = new FrameInput(.5+(i/6)*3,190,.5,0,0,256,16,-4,20,true,
                        view,projection,new Quaternionf(),1,2,true,false);
            }
            store.synchronize(views[0],this);
            long[] data = new long[Hks.count(in)];
            int[] queue = new int[4096];
            for (int i=0; i<data.length; i++) {
                BitSet blocks = Hks.read(in);
                int count = blocks.cardinality();
                data[i] = count < 256 ? SectionMesh.OPEN : count == 4096 ? 0 : Hks.reference(blocks,queue);
            }
            if (in.read()!=-1) throw new IOException("Trailing HKS data");
            int index = 0;
            for (int z=-16; z<=16; z++) for (int x=-16; x<=16; x++) {
                for (int y=-4; y<20; y++) {
                    var s=store.find(x,y,z);
                    s.connectivity=y>=8 ? SectionMesh.OPEN : data[(index++*109)%data.length];
                    s.compiled=true;
                    s.dirty=false;
                }
            }
            // The cold pass uses a fresh visibility table for every view, without retained rows or sight lines.
            long check = 1;
            for (int i=0; i<views.length; i++) {
                check = sample(check, new VisibleSections(new Counters()), i, true);
                for (int z=-16; z<=16; z++) for (int x=-16; x<=16; x++) {
                    store.visitColumn(x,z,s -> { s.visit=0; s.row=-1; });
                }
            }
            expected = check;
        }

        private long sample(long hash, VisibleSections list, int i, boolean cold) {
            FrameInput frame = views[i];
            if (updates) {
                // Restore each column before advancing. All iterations therefore start open.
                int x=5+((i/2)*5)%11, z=((i/2)*3)%9-4;
                for (int y=8; y<=12; y++) {
                    var s = store.find(x,y,z);
                    store.publish(s,(i&1)==0 ? CLOSED : SectionMesh.EMPTY,null);
                }
            }
            frustum.update(frame);
            if (cold || !updates || i==0) list.invalidate();
            list.update(store,frame,frustum);
            if (list.size()<256) throw new AssertionError("Missing visibility volume");
            for (int row=0; row<list.size(); row++) {
                var s=list.get(row);
                if (s.row!=row) throw new AssertionError("Wrong visible index");
                hash=hash*31+Cell.section(s.x,s.y,s.z);
                hash=hash*31+s.entrances;
            }
            return hash;
        }

        @Override public long execute() {
            long hash=1;
            for (int i=0; i<views.length; i++) hash=sample(hash,visible,i,false);
            return hash;
        }

        @Override public void validate(long result) {
            if (result!=expected) throw new AssertionError("Walk row, entrance or ordering mismatch");
        }
        @Override public boolean loaded(int x,int z) { return true; }
        @Override public boolean lightReady(int x,int y,int z) { return true; }
        @Override public void beginCapture() { throw new AssertionError(); }
        @Override public Snapshot capture(int x,int y,int z) { throw new AssertionError(); }
        @Override public void endCapture() { throw new AssertionError(); }
    }
}
