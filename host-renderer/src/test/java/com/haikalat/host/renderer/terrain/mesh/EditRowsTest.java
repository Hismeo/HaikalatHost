package com.haikalat.host.renderer.terrain.mesh;

import com.haikalat.host.renderer.api.asset.Layer;
import com.haikalat.host.renderer.api.input.Cell;
import com.haikalat.host.renderer.api.input.EditInput;
import com.haikalat.host.renderer.api.input.SectionInput.ModelSink;
import com.haikalat.host.renderer.terrain.Inputs;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class EditRowsTest {
    static final class Slab extends Inputs.Empty implements EditInput {
        final int[] material = new int[Cell.COUNT], lights = new int[Cell.COUNT];
        Generation token=new Generation();
        int calls, unknown=-1;
        boolean smooth=true;
        static final int[] FACE=new int[32];
        Slab() {
            for (int x=0; x<16; x++) for (int z=0; z<16; z++) material[Cell.index(x,4,z)]=1;
        }
        @Override public int flags(int i) {
            return material[i]==0 ? Cell.AIR : Cell.SOLID|Cell.FULL|Cell.MODEL|Cell.DIRECTIONAL;
        }
        @Override public int light(int i) { return lights[i]; }
        @Override public Generation editGeneration() { return token; }
        @Override public boolean editAmbient() { return smooth; }
        @Override public int editSample(int i) { return i==unknown ? -1 : material[i] | lights[i]; }
        @Override public void quads(int i,int faces,ModelSink out) {
            calls++;
            Layer layer=switch(material[i]) {
                case 3 -> Layer.CUTOUT;
                case 4 -> Layer.TRANSLUCENT;
                case 5 -> Layer.CUTOUT_MIPPED;
                default -> Layer.SOLID;
            };
            for (Cell.Face f:Cell.Face.values()) if ((faces&f.bit)!=0)
                out.quad(layer,f,FACE,material[i],1,smooth,0,0,0);
        }
    }

    final Slab slab=new Slab();
    final EditRows cache=new EditRows();
    final SectionBuilder builder=new SectionBuilder();

    private int compare() {
        var reference=new SectionBuilder().build(slab,0,0,0,()->false);
        slab.calls=0;
        var mesh=builder.build(slab,0,0,0,()->false,null,0,null,cache);
        assertEquals(reference.connectivity(),mesh.connectivity());
        assertEquals(reference.bytes(),mesh.bytes());
        for (int i=0; i<Layer.COUNT; i++) assertArrayEquals(reference.layers()[i],mesh.layers()[i]);
        return slab.calls;
    }

    @Test void editsAndDiagonalLightSamplesOnlyInvalidateAffectedRows() {
        assertEquals(256,compare());
        assertEquals(0,compare());
        slab.material[Cell.index(5,4,6)]=0;
        assertEquals(47,compare());
        assertEquals(13,cache.reused());
        slab.lights[Cell.index(16,5,16)]=0xf000f0;
        assertEquals(16,compare());
        slab.material[Cell.index(5,4,6)]=2;
        assertEquals(48,compare());
    }

    @Test void unknownInputAndResourceChangesCannotReuseOldRows() {
        compare();
        slab.unknown=Cell.index(2,4,2);
        assertEquals(48,compare());
        assertEquals(48,compare());
        slab.unknown=-1;
        assertEquals(48,compare());
        assertEquals(0,compare());
        slab.token=new EditInput.Generation();
        assertEquals(256,compare());
        slab.smooth=false;
        assertEquals(256,compare());
    }

    @Test void mixedLayersKeepOriginalOrderWhenARowChangesMaterialOrDisappears() {
        for (int z=0;z<16;z++) for (int x=1;x<4;x++) slab.material[Cell.index(x,4,z)]=x+2;
        assertEquals(256,compare());
        assertEquals(0,compare());
        slab.material[Cell.index(3,4,5)]=4;
        assertEquals(48,compare());
        for (int x=0;x<16;x++) slab.material[Cell.index(x,4,7)]=0;
        assertEquals(32,compare());
        assertEquals(0,compare());
        slab.unknown=Cell.index(2,5,10);
        assertEquals(48,compare());
    }

    @Test void largeCachedRowsCanExceedFreshOrRecycledScratchSpace() {
        for (int z=0;z<16;z+=2) for(int x=0;x<16;x+=2)
            slab.material[Cell.index(x,4,z)]=0;
        compare();
        var fresh=new SectionBuilder(false,false,new MeshExchange(1));
        var expected=builder.build(slab,0,0,0,()->false);
        var restored=fresh.build(slab,0,0,0,()->false,null,0,null,cache);
        assertEquals(16,cache.reused());
        assertEquals(expected.bytes(),restored.bytes());
        assertArrayEquals(expected.layers()[0],java.util.Arrays.copyOf(restored.layers()[0],expected.layers()[0].length));
    }
}
