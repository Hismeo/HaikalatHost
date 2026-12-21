package com.haikalat.host.renderer.terrain.mesh;

import com.haikalat.host.renderer.api.asset.Layer;
import com.haikalat.host.renderer.api.asset.Sprite;
import com.haikalat.host.renderer.api.input.SectionInput.Fluid;
import com.haikalat.host.renderer.api.input.BorderInput;
import com.haikalat.host.renderer.api.input.Cell;
import com.haikalat.host.renderer.api.input.Cell.Face;
import com.haikalat.host.renderer.api.input.SectionInput.ModelSink;
import com.haikalat.host.renderer.api.input.SectionInput.VertexSink;
import com.haikalat.host.renderer.terrain.Inputs;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class BorderMeshTest {
    private static final int EAST=BorderInput.column(1,0), NORTH=BorderInput.column(0,-1);
    private static final int CORNER=BorderInput.column(1,-1);
    private static final int CENTER=Cell.index(8,3,8), TINT=Cell.index(12,3,6);
    private static final int EDGE=Cell.index(15,3,5), SEAM=Cell.index(15,3,0), TOP=Cell.index(8,3,0);

    private static final class View extends Inputs.Empty implements BorderInput.View {
        final int absent;
        final Set<Integer> visited = new HashSet<>();
        int dependencies, reads, extraCalls;
        View(int absent) { this.absent=absent; }
        public int missingColumns() { return absent; }
        public int takeDependencies() { int mask=dependencies; dependencies=0; return mask; }
        public int flags(int i) {
            reads++;
            if (i==CENTER) return Cell.MODEL|Cell.BLOCK_ENTITY;
            if (i==EDGE || i==SEAM || i==TOP || i==TINT) return Cell.SOLID|Cell.MODEL;
            if ((absent&EAST)==0 && i==EDGE+1) return Cell.SOLID;
            return Cell.AIR;
        }
        public void quads(int i,int faces,ModelSink sink) {
            assertTrue(visited.add(i));
            if (i==TINT) dependencies=EAST;
            if ((faces&Face.EAST.bit)==0) return;
            int[] raw=new int[32];
            for (int j=0;j<32;j+=8) raw[j+3]=-1;
            int affected = BorderInput.footprint(Cell.x(i),Cell.z(i),1) | dependencies;
            for (var layer:Layer.values())
                sink.quad(layer,Face.UP,raw,~(absent&affected),1,false,0,0,0);
        }
        public void extras(VertexSink out) {
            extraCalls++;
            for (int j=0;j<4;j++) out.vertex(Layer.TRANSLUCENT,1,2,3,-1,0,0,0);
        }
    }

    @Test void identicalCellsReuseTheBorderOnlyWhenNeitherSnapshotHasExtensionGeometry() {
        class Constant extends Inputs.Empty implements BorderInput.View {
            int color = -1;
            boolean extra;
            int extras;
            public int missingColumns() { return EAST; }
            public int flags(int i) { return i == EDGE ? Cell.MODEL : Cell.AIR; }
            public void quads(int i,int faces,ModelSink out) {
                int[] raw = new int[32];
                for (int p=3;p<32;p+=8) raw[p]=color;
                for (var layer : Layer.values()) out.quad(layer,Face.UP,raw,-1,1,false,0,0,0);
            }
            public void extras(VertexSink out) {
                extras++;
                if (extra) for (int j=0;j<4;j++) out.vertex(Layer.TRANSLUCENT,0,0,0,-1,0,0,0);
            }
        }
        for (boolean compact : new boolean[]{false,true}) {
            var b = new SectionBuilder(compact,true);
            var data = new Constant();
            var initial = new BorderMesh(EAST);
            var first = b.build(data,0,0,0,()->false,null,0,initial);
            assertTrue(first.bytes()>0);
            assertFalse(first.unchanged());
            var savedAgain = new BorderMesh(EAST);
            var same = b.build(data,0,0,0,()->false,initial,EAST,savedAgain);
            assertTrue(same.unchanged());
            for (int i=0;i<Layer.COUNT;i++) {
                assertSame(initial.layers[i],savedAgain.layers[i]);
                if (!same.compact(i)) assertSame(initial.layers[i],same.layers()[i]);
            }
            assertNotSame(initial.spans,savedAgain.spans);
            data.color = 0xff000000;
            assertFalse(b.build(data,0,0,0,()->false,initial,EAST,null).unchanged());
            data.color = -1;
            data.extra = true;
            var extended = new BorderMesh(EAST);
            assertFalse(b.build(data,0,0,0,()->false,initial,EAST,extended).unchanged());
            data.extra = false;
            assertFalse(b.build(data,0,0,0,()->false,extended,EAST,null).unchanged());
            assertEquals(5,data.extras);
        }
    }

    @Test void uploadReleaseAndTheNextJobCannotOverwriteAnIncompleteMesh() {
        var pool = new MeshExchange(2);
        var builder = new SectionBuilder(false,true,pool);
        int missing = EAST|NORTH|CORNER;
        var first = new BorderMesh(missing);
        var output = builder.build(new View(missing),0,0,0,()->false,null,0,first);
        int[] spans = first.spans.clone();
        int[][] expected = java.util.Arrays.stream(first.layers).map(int[]::clone).toArray(int[][]::new);
        int solid = Layer.SOLID.ordinal();
        assertSame(first.layers[solid],output.layers()[solid]);
        assertNotSame(first.layers[BorderMesh.WATER],output.layers()[BorderMesh.WATER]);
        pool.release(output);
        var interrupted = new BorderMesh(EAST);
        assertNull(builder.build(new View(EAST),0,0,0,()->true,null,0,interrupted));
        for (int mask : new int[]{NORTH,EAST,CORNER,missing}) {
            var next = new BorderMesh(mask);
            var later = builder.build(new View(mask),0,0,0,()->false,null,0,next);
            pool.release(later);
            assertNotSame(first.spans,next.spans);
        }
        var patch = new BorderMesh(NORTH|CORNER);
        var result = builder.build(new View(patch.missing),0,0,0,()->false,first,EAST,patch);
        assertSame(patch.layers[solid],result.layers()[solid]);
        pool.release(result);
        assertArrayEquals(spans,first.spans);
        for (int i=0;i<expected.length;i++) assertArrayEquals(expected[i],first.layers[i]);
    }

    @Test void onlyChangedCellsRunAndEveryLayerMatchesACompleteRebuildAfterEachArrival() {
        for (boolean compact:new boolean[]{false,true}) {
            var builder=new SectionBuilder(compact,true);
            int mask=EAST|NORTH|CORNER;
            var previous=new BorderMesh(mask);
            var initial=builder.build(new View(mask),0,0,0,()->false,null,0,previous);
            var interior=initial.partition().interior();
            assertTrue(interior.bytes()>0);
            assertEquals(1,interior.quads(Layer.TRANSLUCENT.ordinal()));
            for (int arriving:new int[]{EAST,CORNER,NORTH}) {
                mask &= ~arriving;
                var next=mask==0 ? null : new BorderMesh(mask);
                var view=new View(mask);
                var patched=builder.build(view,0,0,0,()->false,previous,arriving,next);
                assertEquals(arriving==EAST ? Set.of(EDGE,SEAM,TINT)
                        : arriving==CORNER ? Set.of(SEAM) : Set.of(SEAM,TOP),view.visited);
                assertTrue(view.reads<100);
                assertEquals(1,view.extraCalls);
                var full=builder.build(new View(mask),0,0,0,()->false);
                assertEquals(full.connectivity(),patched.connectivity());
                assertEquals(full.compactMask(),patched.compactMask());
                assertArrayEquals(full.local(),patched.local());
                assertArrayEquals(full.global(),patched.global());
                assertNull(patched.partition().interior());
                assertEquals(full.bytes(),patched.bytes()+interior.bytes());
                for (int i=0;i<Layer.COUNT;i++) assertArrayEquals(full.layers()[i],join(interior,patched,i));
                previous=next;
            }
        }
    }

    // Fixture traversal emits the stable center after all boundary cells, before extras.
    private static int[] join(SectionMesh interior, SectionMesh edge, int i) {
        int[] a=interior.layers()[i], b=edge.layers()[i];
        int[] joined=java.util.Arrays.copyOf(b,a.length+b.length);
        int tail=i==Layer.TRANSLUCENT.ordinal() && a.length!=0 ? 28 : 0;
        System.arraycopy(a,0,joined,b.length-tail,a.length);
        System.arraycopy(b,b.length-tail,joined,joined.length-tail,tail);
        return joined;
    }

    @Test void orderedFacesKeepTheirCellOrderWhenSparseRangesGrowOrDisappear() {
        var layers = new Layer[]{Layer.CUTOUT_MIPPED,Layer.CUTOUT,Layer.TRIPWIRE};
        class Leaves extends Inputs.Empty implements BorderInput.View {
            final int absent;
            int dependency, visited;
            Leaves(int absent) { this.absent = absent; }
            public int missingColumns() { return absent; }
            public int takeDependencies() {
                int value = dependency;
                dependency = 0;
                return value;
            }
            public int flags(int cell) {
                int x = Cell.x(cell);
                return Cell.y(cell)==3 && Cell.z(cell)==6 && x>=1 && x<=5 ? Cell.MODEL : Cell.AIR;
            }
            public void quads(int cell, int faces, ModelSink sink) {
                int x = Cell.x(cell);
                visited |= 1<<x;
                dependency = x==2 ? EAST : x==4 ? NORTH : 0;
                if (x==2 && (absent&EAST)!=0 || x==4 && (absent&NORTH)==0) return;
                int[] raw = new int[32];
                for (int i=3; i<32; i+=8) raw[i] = -1;
                for (Layer layer : layers) sink.quad(layer,Face.UP,raw,-1,1,false,0,0,0);
            }
            public void extras(VertexSink out) {
                for (Layer layer : layers)
                    for (int j=0; j<4; j++) out.vertex(layer,9,3,6,-1,0,0,0);
            }
        }
        for (boolean compact : new boolean[]{false,true}) {
            var builder = new SectionBuilder(compact,true);
            int mask = EAST|NORTH;
            BorderMesh previous = null;
            for (int arriving : new int[]{0,EAST,NORTH}) {
                mask &= ~arriving;
                var next = mask==0 ? null : new BorderMesh(mask);
                var view = new Leaves(mask);
                var mesh = builder.build(view,0,0,0,()->false,previous,arriving,next);
                assertEquals(arriving==0 ? 0b111110 : arriving==EAST ? 1<<2 : 1<<4,view.visited);
                if (next!=null) assertEquals(2*BorderMesh.STRIDE,next.size);
                var full = builder.build(new Leaves(mask),0,0,0,()->false);
                for (Layer layer : layers) {
                    int i = layer.ordinal();
                    if (previous==null) assertEquals(0,mesh.partition().interior().quads(i));
                    assertArrayEquals(full.layers()[i],mesh.layers()[i]);
                }
                previous = next;
            }
        }
    }

    @Test void oneChangedLayerDoesNotCopyItsUnchangedSiblingOrMutateEarlierRepairs() {
        class Mixed extends Inputs.Empty implements BorderInput.View {
            int faces, calls;
            final int[] raw = new int[32];
            public int missingColumns() { return EAST|NORTH; }
            public int flags(int i) { return i==EDGE || i==CENTER || i==TOP ? Cell.MODEL : Cell.AIR; }
            public void quads(int i,int mask,ModelSink out) {
                calls++;
                out.quad(Layer.CUTOUT_MIPPED,Face.UP,raw,-1,1,false,0,0,0);
                int n = i==EDGE ? faces : 1;
                for (int j=0;j<n;j++) out.quad(Layer.TRIPWIRE,Face.UP,raw,-1,1,false,0,0,0);
            }
        }
        var b = new SectionBuilder();
        var v = new Mixed();
        var previous = new BorderMesh(EAST|NORTH);
        b.build(v,0,0,0,()->false,null,0,previous);
        int leaves = Layer.CUTOUT_MIPPED.ordinal(), wire = Layer.TRIPWIRE.ordinal();
        for (int n:new int[]{1,20_000,0,3,3}) {
            var next = new BorderMesh(EAST|NORTH);
            int[] old = previous.layers[wire].clone();
            v.faces = n;
            v.calls = 0;
            var patch = b.build(v,0,0,0,()->false,previous,EAST,next);
            assertEquals(1,v.calls);
            assertSame(previous.layers[leaves],next.layers[leaves]);
            assertSame(next.layers[leaves],patch.layers()[leaves]);
            assertArrayEquals(old,previous.layers[wire]);
            assertEquals(old.length==(n+2)*BorderMesh.QUAD,patch.unchanged());
            assertArrayEquals(b.build(v,0,0,0,()->false).layers()[wire],patch.layers()[wire]);
            previous = next;
        }
    }

    @Test void randomSparseRepairsMatchFullWordsIncludingAnchorsAndExtensions() {
        int south = BorderInput.column(0,1);
        int[] arrivals = {EAST,CORNER,NORTH,south};
        var layers = new Layer[]{Layer.CUTOUT_MIPPED,Layer.CUTOUT,Layer.TRIPWIRE,Layer.TRANSLUCENT};
        class Strip extends Inputs.Empty implements BorderInput.View {
            final int seed, missing;
            final int[] raw = new int[32];
            final Set<Integer> visits = new HashSet<>();
            int dependency, extras;
            Strip(int seed,int missing) { this.seed=seed; this.missing=missing; }
            public int missingColumns() { return missing; }
            public int flags(int cell) { return Cell.y(cell)==3 ? Cell.MODEL : Cell.AIR; }
            public int takeDependencies() { int mask=dependency; dependency=0; return mask; }
            public void quads(int cell,int faces,ModelSink out) {
                assertTrue(visits.add(cell));
                int id = seed ^ cell*0x45d9f3b;
                // One tint lookup starts depending on north only after east arrives.
                dependency = (id&7)==0 ? ((missing&EAST)!=0 ? EAST : NORTH) : 0;
                int mask = missing & (BorderInput.footprint(Cell.x(cell),Cell.z(cell),1)|dependency);
                for (var layer:layers) {
                    int key = Integer.rotateRight(id,layer.ordinal()*3) + mask*7;
                    for (int j=0;j<(key&3);j++) {
                        for (int k=3;k<32;k+=8) raw[k] = key+j;
                        out.quad(layer,Face.UP,raw,-1,1,false,0,0,0);
                    }
                }
            }
            public void extras(VertexSink out) {
                extras++;
                if ((seed&missing)!=0) for (var layer:layers)
                    for (int i=0;i<4;i++) out.vertex(layer,1,2,3,seed,0,0,0);
            }
        }
        var random = new Random(0x56dec);
        var builder = new SectionBuilder(false,true,new MeshExchange(2));
        var reference = new SectionBuilder();
        for (int trial=0;trial<24;trial++) {
            int seed = random.nextInt(), missing = EAST|CORNER|NORTH|south;
            for (int i=arrivals.length-1;i>0;i--) {
                int j=random.nextInt(i+1), t=arrivals[i]; arrivals[i]=arrivals[j]; arrivals[j]=t;
            }
            var previous = new BorderMesh(missing);
            var first = builder.build(new Strip(seed,missing),0,0,0,()->false,null,0,previous);
            var stable = first.partition().interior().layers()[BorderMesh.WATER];
            for (int arriving:arrivals) {
                missing &= ~arriving;
                var expected = new HashSet<Integer>();
                for (int at=0;at<previous.size;at+=BorderMesh.STRIDE)
                    if ((previous.spans[at+1]&arriving)!=0) expected.add(previous.spans[at]);
                var view = new Strip(seed,missing);
                var next = missing==0 ? null : new BorderMesh(missing);
                var patch = builder.build(view,0,0,0,()->false,previous,arriving,next);
                assertEquals(expected,view.visits);
                assertEquals(1,view.extras);
                var full = reference.build(new Strip(seed,missing),0,0,0,()->false);
                assertEquals(full.bytes(),patch.bytes()+first.partition().interior().bytes());
                for (var layer:layers) {
                    int i=layer.ordinal();
                    int[] actual=patch.layers()[i];
                    if (i==BorderMesh.WATER) actual=interleave(stable,actual,patch.partition().waterBefore());
                    assertArrayEquals(full.layers()[i],actual);
                }
                previous = next;
            }
        }
    }

    private static int[] interleave(int[] stable,int[] edge,int[] anchors) {
        int[] all = Arrays.copyOf(edge,edge.length+stable.length);
        int p=0, q=0;
        for (int anchor:anchors) {
            int end=anchor*BorderMesh.QUAD;
            System.arraycopy(stable,p,all,p+q,end-p);
            p=end;
            System.arraycopy(edge,q,all,p+q,BorderMesh.QUAD);
            q+=BorderMesh.QUAD;
        }
        System.arraycopy(stable,p,all,p+q,stable.length-p);
        System.arraycopy(edge,q,all,stable.length+q,edge.length-q);
        return all;
    }

    @Test void transparentTiesKeepTheOrderAcrossDisjointPhysicalRanges() {
        var inner=new com.haikalat.host.renderer.terrain.sort.TranslucentOrder(new int[2*28]);
        var combined=new com.haikalat.host.renderer.terrain.sort.TranslucentOrder(
                inner,200,new int[3*28],40,new int[]{0,1});
        combined.update(0,0,0);
        var indices=java.nio.IntBuffer.allocate(30);
        combined.write(indices);
        int[] expected={40,200,44,204,48};
        for (int i=0;i<5;i++) assertEquals(expected[i],indices.get(6*i));
    }

    @Test void diagonalWaterHeightsAndSmoothLightChangeWithoutTouchingInteriorModels() {
        class Water extends Inputs.Empty implements BorderInput.View {
            final int absent;
            int interior;
            Water(int absent) { this.absent=absent; }
            public int missingColumns() { return absent; }
            public int flags(int i) {
                if (i==SEAM) return Cell.FLUID|Cell.MODEL;
                return i==CENTER ? Cell.MODEL : Cell.AIR;
            }
            public void quads(int i,int faces,ModelSink sink) {
                if (i==CENTER) interior++;
                var raw=new int[32];
                for (int j=0;j<32;j+=8) {
                    raw[j]=Float.floatToIntBits(1);
                    raw[j+1]=Float.floatToIntBits(j<16 ? 0 : 1);
                    raw[j+3]=-1;
                }
                sink.quad(Layer.CUTOUT,Face.EAST,raw,-1,1,true,0,0,0);
            }
            public int light(int i) { return Cell.x(i)==16 && Cell.z(i)<0 && absent==0 ? 0x200010 : 0xf000f0; }
            public Fluid fluid(int i,VertexSink sink) {
                var sprite=new Sprite(0,0,0,1,1);
                return new Fluid(0,Layer.TRANSLUCENT,-1,Face.UP.bit,0,sprite,sprite,null,0,0,0,false);
            }
            public float fluidHeight(int i,int fluidId) {
                if (Cell.x(i)==16 && Cell.z(i)<0) return absent==0 ? 1 : 0;
                return .5f;
            }
        }
        var builder=new SectionBuilder();
        var saved=new BorderMesh(CORNER);
        var first=builder.build(new Water(CORNER),0,0,0,()->false,null,0,saved);
        var view=new Water(0);
        var patch=builder.build(view,0,0,0,()->false,saved,CORNER,null);
        assertEquals(0,view.interior);
        var full=builder.build(new Water(0),0,0,0,()->false);
        for (var layer:new Layer[]{Layer.TRANSLUCENT,Layer.CUTOUT}) {
            int i=layer.ordinal();
            var stable=first.partition().interior();
            assertFalse(java.util.Arrays.equals(join(stable,first,i),full.layers()[i]));
            assertArrayEquals(full.layers()[i],join(stable,patch,i));
        }
    }

    @Test void sparseFaceMasksMatchDenseMasksAcrossAnEntireSolidSection() {
        var builder=new SectionBuilder();
        class Solid extends Inputs.Empty implements BorderInput.View {
            final int mask;
            Solid(int mask) { this.mask=mask; }
            public int missingColumns() { return mask; }
            public int flags(int i) {
                return Cell.x(i)==16 && mask!=0 ? Cell.AIR : Cell.SOLID|Cell.MODEL|Cell.DIRECTIONAL;
            }
            public void quads(int i,int faces,ModelSink sink) {
                assertEquals(Face.EAST.bit,faces);
                sink.quad(Layer.SOLID,Face.EAST,new int[32],-1,1,true,0,0,0);
            }
        }
        var saved=new BorderMesh(EAST);
        assertEquals(256,builder.build(new Solid(EAST),0,0,0,()->false,null,0,saved).quads(0));
        assertNull(builder.build(new Solid(0),0,0,0,()->true,saved,EAST,null));
        var repaired=builder.build(new Solid(0),0,0,0,()->false,saved,EAST,null);
        assertEquals(0,repaired.bytes());
        assertEquals(0,repaired.connectivity());
    }
}
