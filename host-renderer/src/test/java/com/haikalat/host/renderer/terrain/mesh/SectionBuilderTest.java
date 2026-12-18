package com.haikalat.host.renderer.terrain.mesh;

import com.haikalat.host.renderer.api.asset.Layer;
import com.haikalat.host.renderer.api.input.Cell;
import com.haikalat.host.renderer.api.input.Cell.Face;
import com.haikalat.host.renderer.api.input.SectionInput.ModelSink;
import com.haikalat.host.renderer.api.input.SectionInput.VertexSink;
import com.haikalat.host.renderer.terrain.Inputs;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SectionBuilderTest {
    final SectionBuilder builder = new SectionBuilder();

    @Test void noGeometryOrCancelledJobsCannotLeakPriorScratch() {
        var empty=new Inputs.Empty();
        assertNull(builder.build(empty,0,0,0,()->true));
        var mesh=builder.build(empty,0,0,0,()->false);
        assertEquals(0,mesh.bytes());
        assertEquals(SectionMesh.OPEN,mesh.connectivity());
        assertEquals(5,mesh.layers().length);
        for (int[] layer:mesh.layers()) assertEquals(0,layer.length);
    }

    @Test void scratchStorageIsReleasedEvenWhenTheConsumerCancelsOrThrows() {
        var source = new Inputs.Empty() {
            int completed;
            boolean fail;
            @Override public int flags(int i) {
                if (fail) throw new IllegalStateException("model");
                return super.flags(i);
            }
            @Override public void afterBuild() { completed++; }
        };
        var builder = new SectionBuilder();
        assertNull(builder.build(source,0,0,0,() -> true));
        assertEquals(1,source.completed);
        source.fail = true;
        assertThrows(IllegalStateException.class,() -> builder.build(source,0,0,0,() -> false));
        assertEquals(2,source.completed);
        source.fail = false;
        assertNotNull(builder.build(source,0,0,0,() -> false));
        assertEquals(3,source.completed);
    }

    @Test void incompleteCustomGeometryIsRejected() {
        var source=new Inputs.Empty() {
            public void extras(VertexSink output) { output.vertex(Layer.SOLID,0,0,0,-1,0,0,0); }
        };
        assertThrows(IllegalStateException.class,()->builder.build(source,0,0,0,()->false));
        assertEquals(0,builder.build(new Inputs.Empty(),0,0,0,()->false).bytes());
    }

    @Test void fullCollisionWithNoOcclusionDoesNotDropModelFaces() {
        int cell=Cell.index(2,1,2);
        int[] seen={0};
        builder.build(new Inputs.Empty() {
            @Override public int flags(int i) {
                return i==cell ? Cell.MODEL|Cell.FULL|Cell.DIRECTIONAL : Cell.SOLID;
            }
            @Override public void quads(int i,int faces,ModelSink out) { seen[0]=faces; }
        },0,0,0,()->false);
        assertEquals(63,seen[0]);
    }

    @Test void occludingHaloSuppressesTheAdjacentFaceAndKeepsAllFiveLayers() {
        int origin=Cell.index(0,0,0);
        int other=Cell.index(1,2,3);
        var source=new Inputs.Empty() {
            public int flags(int i) {
                if (i==origin) return Cell.MODEL|Cell.SOLID|Cell.FULL|Cell.BLOCK_ENTITY;
                if (i==other) return Cell.BLOCK_ENTITY;
                return i==origin-1?Cell.SOLID:Cell.AIR;
            }
            public boolean globalEntity(int i) { return i==other; }
            public void quads(int i,int faces,ModelSink out) {
                assertEquals(63 & ~Face.WEST.bit,faces);
                int[] raw=new int[32];
                for (int v=0;v<4;v++) {
                    raw[8*v+1]=Float.floatToIntBits(1);
                    raw[8*v+3]=-1;
                }
                for (var layer:Layer.values()) out.quad(layer,Face.UP,raw,-1,1,true,.5f,0,0);
            }
        };
        var mesh=builder.build(source,-1,2,3,()->false);
        assertEquals(5*28*4,mesh.bytes());
        assertArrayEquals(new long[]{Cell.block(-16,32,48)},mesh.local());
        assertArrayEquals(new long[]{Cell.block(-15,34,51)},mesh.global());
        for (int[] data:mesh.layers()) {
            assertEquals(28,data.length);
            assertEquals(.5f,Float.intBitsToFloat(data[0]));
            assertEquals(1,Float.intBitsToFloat(data[1]));
            assertEquals(-1,data[3]);
            assertEquals(0xf000f0,data[6]);
        }
        var next=builder.build(new Inputs.Empty(),-1,2,3,()->false);
        assertEquals(0,next.global().length);
        assertEquals(0,next.local().length);
        assertEquals(28,mesh.layers()[4].length);
    }

    @Test void completelyOpaqueSectionHasNoConnectivity() {
        var source=new Inputs.Empty() { public int flags(int i) { return Cell.SOLID; } };
        assertEquals(0,builder.build(source,0,0,0,()->false).connectivity());
    }
}
