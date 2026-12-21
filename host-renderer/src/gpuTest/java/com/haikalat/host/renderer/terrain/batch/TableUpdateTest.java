package com.haikalat.host.renderer.terrain.batch;

import com.haikalat.host.renderer.api.asset.Layer;
import com.haikalat.host.renderer.api.input.FrameInput;
import com.haikalat.host.renderer.api.input.SectionInput;
import com.haikalat.host.renderer.diagnostics.Counters;
import com.haikalat.host.renderer.scene.Frustum;
import com.haikalat.host.renderer.terrain.mesh.CompactVertices;
import com.haikalat.host.renderer.terrain.mesh.SectionMesh;
import com.haikalat.host.renderer.terrain.section.Section;
import com.haikalat.host.renderer.terrain.section.SectionStore;
import com.haikalat.host.renderer.terrain.upload.TerrainArena;
import com.haikalat.host.renderer.terrain.visibility.VisibleSections;
import com.kaleblangley.haikalat.backend.buffer.GlBuffer;
import org.joml.Matrix4f;
import org.joml.Quaternionf;

import java.lang.invoke.MethodHandles;
import static org.lwjgl.opengl.GL46C.*;

/** Read actual resident MDI data, including untouched rows, after sparse and structural edits. */
final class TableUpdateTest {
    private static final FrameInput FRAME = new FrameInput(4,4,4,.4f,17,64,4,0,1,false,new Matrix4f(),
            new Matrix4f().ortho(-100,100,-100,100,-100,100),new Quaternionf(),2,3,true,false);

    private static final SectionInput GRID = new SectionInput() {
        public boolean loaded(int x,int z) { return Math.abs(x)<=2 && Math.abs(z)<=2; }
        public boolean lightReady(int x,int y,int z) { return true; }
        public void beginCapture() { throw new AssertionError(); }
        public Snapshot capture(int x,int y,int z) { throw new AssertionError(); }
        public void endCapture() { throw new AssertionError(); }
    };

    static void run() {
        for (boolean compute : new boolean[]{false,true}) {
            exercise(Layer.SOLID,compute,false);
            exercise(Layer.SOLID,compute,true);
            exercise(Layer.TRANSLUCENT,compute,false);
        }
        splitRanges();
        System.out.println("PASS 6 GPU terrain table configurations, sparse replacements, hidden rows, structural edits and split pages");
    }

    /** Page order can put the interior after its border. A subsequent sparse edit
     * must replace the border even when both commands refer to the same section. */
    private static void splitRanges() {
        var stats = new Counters();
        var visible = new VisibleSections(stats);
        var frustum = new Frustum();
        frustum.update(FRAME);
        try (var arena = new TerrainArena(stats,true); var batch = new TerrainBatch(Layer.SOLID,false,true)) {
            var store = new SectionStore(arena::retire);
            store.synchronize(FRAME,GRID);
            for (int x=-2;x<=2;x++) for (int z=-2;z<=2;z++)
                replace(arena,store,store.find(x,0,z),Layer.SOLID,1);
            visible.update(store,FRAME,frustum);
            var section = visible.get(3);
            int layer = Layer.SOLID.ordinal();
            int[][] packed = SectionMesh.EMPTY.layers().clone();
            packed[layer] = new int[4 * CompactVertices.WORDS];
            var body = new SectionMesh(packed,SectionMesh.OPEN,SectionMesh.NO_ENTITIES,SectionMesh.NO_ENTITIES,
                    packed[layer].length * 4,1 << layer,null);
            long interior = -1;
            for (int quads=2;quads<=3;quads++) {
                int[][] layers = SectionMesh.EMPTY.layers().clone();
                layers[layer] = new int[quads * 4 * SectionMesh.WORDS];
                var split = new SectionMesh.Partition(quads == 2 ? body : null, SectionMesh.NO_VERTICES);
                var mesh = new SectionMesh(layers,SectionMesh.OPEN,SectionMesh.NO_ENTITIES,SectionMesh.NO_ENTITIES,
                        layers[layer].length * 4 + (quads == 2 ? body.bytes() : 0),0,null,null,split);
                store.publish(section,mesh,arena.upload(mesh,section.mesh,0,0,0));
                arena.flush();
                batch.prepare(FRAME,visible,stats);
                var extra = section.mesh.secondary(layer);
                if (extra.page(layer) == section.mesh.page(layer)) throw new AssertionError("Expected separate pages");
                if (quads == 2) interior = extra.generation;
                if (extra.generation != interior) throw new AssertionError("Replaced the interior");
                int[] data = new int[(visible.size()+1)*8];
                glGetNamedBufferSubData(buffer(batch,"commands"),0,data);
                for (int i=0; i<=visible.size(); i++) {
                    var expected = i == visible.size() ? extra : visible.get(i).mesh;
                    int p=i*8;
                    if (data[p]!=expected.count[layer] || data[p+3]!=expected.base[layer] || data[p+4]!=i
                            || data[p+6]!=(int)expected.generation || data[p+7]!=(int)(expected.generation>>>32))
                        throw new AssertionError("Wrong cross-page command at " + i);
                }
            }
            if (stats.tablePatches!=1 || stats.patchedRows!=1) throw new AssertionError("Expected one border patch");
            // Dropping the tail of the first page must not shift the compact page's
            // GPU-filtered interior. Reinserting the tail only needs one new command.
            var tail=visible.get(visible.size()-1);
            long before=stats.tableBytes;
            int commandBuffer=buffer(batch,"commands");
            long compactOffset=(long)visible.size()*32;
            glNamedBufferSubData(commandBuffer,compactOffset,new int[]{0});
            replace(arena,store,tail,Layer.SOLID,0);
            arena.flush();
            batch.prepare(FRAME,visible,stats);
            if (stats.tableBytes!=before) throw new AssertionError("Moved the second page on shrink");
            replace(arena,store,tail,Layer.SOLID,1);
            arena.flush();
            batch.prepare(FRAME,visible,stats);
            int[] last=new int[16];
            glGetNamedBufferSubData(commandBuffer,compactOffset-32,last);
            if (stats.tableBytes-before!=44 || last[6]!=(int)tail.mesh.generation
                    || last[8]!=0 || last[14]!=(int)interior)
                throw new AssertionError("Replaced a filtered interior when filling a gap");
            // The compact page now appears first. Both cached page indices are stale.
            var first = visible.get(0);
            store.publish(first,body,arena.upload(body,first.mesh,0,0,0));
            arena.flush();
            batch.prepare(FRAME,visible,stats);
            int[] head = new int[3*8];
            glGetNamedBufferSubData(buffer(batch,"commands"),0,head);
            if (head[6]!=(int)first.mesh.generation || head[14]!=(int)interior
                    || head[22]!=(int)visible.get(1).mesh.generation)
                throw new AssertionError("Stale terrain page order");
            store.clear();
        }
        if (glGetError()!=GL_NO_ERROR) throw new AssertionError("GL error updating split pages");
    }

    private static void exercise(Layer layer, boolean compute, boolean faces) {
        var stats = new Counters();
        var visible = new VisibleSections(stats);
        var frustum = new Frustum();
        frustum.update(FRAME);
        try (var arena = new TerrainArena(stats,false); var batch = new TerrainBatch(layer,compute,faces)) {
            var store = new SectionStore(arena::retire);
            store.synchronize(FRAME,GRID);
            for (int x=-2;x<=2;x++) for (int z=-2;z<=2;z++)
                replace(arena,store,store.find(x,0,z),layer,1);
            visible.update(store,FRAME,frustum);
            int size = visible.size();
            if (size!=25) throw new AssertionError("Visible rows " + size);
            arena.flush();
            batch.prepare(FRAME,visible,stats);
            int stride = faces ? 8 : 5;
            verify(batch,visible,layer,compute,stride,-1);
            if (compute) {
                // Model an untouched row hidden by a previous compute dispatch.
                glNamedBufferSubData(buffer(batch,"commands"),4L,new int[]{0});
            }
            long bytes = stats.tableBytes;
            for (int i : new int[]{9, 2, 9, 1}) {
                replace(arena,store,visible.get(i),layer,i+1);
            }
            arena.flush();
            batch.prepare(FRAME,visible,stats);
            batch.prepare(FRAME,visible,stats);
            if (stats.tablePatches!=1 || stats.patchedRows!=3 || stats.tableRebuilds!=1 || stats.reused!=1
                    || stats.tableBytes-bytes!=3L*(stride*4+(compute ? 32 : 0))) throw new AssertionError("Sparse upload");
            verify(batch,visible,layer,compute,stride,compute ? 0 : -1);
            replace(arena,store,visible.get(8),layer,0);
            arena.flush();
            batch.prepare(FRAME,visible,stats);
            int retained = layer == Layer.TRANSLUCENT ? 16 : 8;
            if (stats.tableRebuilds!=1 || stats.tableRemaps!=1 || stats.tablePatches!=1
                    || stats.retainedTableRows!=retained) throw new AssertionError("Structural edit");
            verify(batch,visible,layer,compute,stride,compute ? 0 : -1);
            if (layer==Layer.SOLID && !compute) {
                long before=stats.tableBytes;
                replace(arena,store,visible.get(0),layer,0);
                arena.flush();
                batch.prepare(FRAME,visible,stats);
                if (stats.tableBytes!=before || stats.retainedTableRows!=retained+23)
                    throw new AssertionError("Repacked the page after dropping the first row");
                verify(batch,visible,layer,false,stride,-1,1);
                replace(arena,store,visible.get(0),layer,2);
                arena.flush();
                batch.prepare(FRAME,visible,stats);
                if (stats.tableBytes-before!=stride*4+12) throw new AssertionError("Reinserted more than the head");
                verify(batch,visible,layer,false,stride,-1);
            }
            store.clear();
        }
        if (glGetError()!=GL_NO_ERROR) throw new AssertionError("GL error updating terrain tables");
    }

    private static void replace(TerrainArena arena, SectionStore store, Section section,
                                Layer layer, int quads) {
        int[][] layers = SectionMesh.EMPTY.layers().clone();
        int[] data = layers[layer.ordinal()] = new int[quads*4*SectionMesh.WORDS];
        for (int k=0;k<data.length;k+=SectionMesh.WORDS) data[k]=Float.floatToIntBits(quads+.25f);
        var bounds = new SectionMesh.Bounds();
        bounds.include(data,data.length);
        var mesh = new SectionMesh(layers, SectionMesh.OPEN, SectionMesh.NO_ENTITIES, SectionMesh.NO_ENTITIES,
                data.length*4, 0, bounds);
        store.publish(section,mesh,arena.upload(mesh,section.mesh,0,0,0));
    }

    private static int buffer(TerrainBatch batch, String name) {
        try {
            var lookup = MethodHandles.privateLookupIn(TerrainBatch.class,MethodHandles.lookup());
            return ((GlBuffer)lookup.findVarHandle(TerrainBatch.class,name,GlBuffer.class).get(batch)).id();
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private static void verify(TerrainBatch batch, VisibleSections visible, Layer layer, boolean compute,
                               int stride, int hidden) {
        verify(batch,visible,layer,compute,stride,hidden,0);
    }

    private static void verify(TerrainBatch batch, VisibleSections visible, Layer layer, boolean compute,
                               int stride, int hidden, int first) {
        int size = visible.layer(layer).cardinality();
        int[] commands = new int[size*stride];
        float[] origins = new float[size*3], bounds = new float[size*8];
        glGetNamedBufferSubData(buffer(batch,"commands"),4L*stride*first,commands);
        glGetNamedBufferSubData(buffer(batch,"origins"),12L*first,origins);
        if (compute) glGetNamedBufferSubData(buffer(batch,"bounds"),0,bounds);
        int l = layer.ordinal(), slot=0;
        for (int i=0;i<visible.size();i++) {
            Section s = visible.get(layer==Layer.TRANSLUCENT ? visible.size()-1-i : i);
            var m = s.mesh;
            if (m==null) continue;
            int p=slot*stride;
            if (commands[p]!=m.count[l] || commands[p+1]!=(slot==hidden ? 0 : 1)
                    || commands[p+2]!=m.first(l) || commands[p+3]!=m.base[l] || commands[p+4]!=slot+first
                    || origins[slot*3]!=s.x*16 || origins[slot*3+2]!=s.z*16
                    || (stride==8 && (commands[p+5]!=m.count[l] || commands[p+6]!=(int)m.generation
                        || commands[p+7]!=(int)(m.generation>>>32)))
                    || (compute && (bounds[slot*8]!=s.x*16+m.bounds.minX-.04f || bounds[slot*8+4]!=s.x*16+m.bounds.maxX+.04f)))
                throw new AssertionError("Data mismatch in " + layer + " row " + slot);
            slot++;
        }
        if (slot!=size) throw new AssertionError("Missing draw");
    }
}
