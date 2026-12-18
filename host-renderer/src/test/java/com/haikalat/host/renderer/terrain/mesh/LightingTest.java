package com.haikalat.host.renderer.terrain.mesh;

import com.haikalat.host.renderer.api.input.Cell;
import com.haikalat.host.renderer.api.input.Cell.Face;
import com.haikalat.host.renderer.terrain.Inputs;
import com.haikalat.host.renderer.api.input.SectionInput.ModelSink;
import java.util.Random;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LightingTest {
    @Test void sharedEdgesMatchAnIndependentPerCornerCalculation() {
        var lighting = new Lighting();
        var data = new Grid();
        var random = new Random(8505);
        int cell=Cell.index(7,7,7);
        for (int round=0; round<24; round++) {
            for (int i=0; i<Cell.COUNT; i++) {
                data.flags[i]=random.nextInt(128);
                data.light[i]=random.nextInt(16)<<20 | random.nextInt(16)<<4;
                if (random.nextInt(4)==0) data.light[i]=0;
                data.ambient[i]=random.nextFloat();
            }
            lighting.reset();
            for (var face:Face.values()) {
                for (boolean outer:new boolean[]{true,false}) {
                    int neighbor=cell+face.step, plane=outer ? neighbor : cell;
                    int base=data.light[outer || (data.flags[neighbor] & Cell.SOLID)==0 ? neighbor : cell];
                    lighting.sample(data,cell,face,outer,true);
                    int reads=data.reads;
                    lighting.sample(data,cell,face,outer,true);
                    assertEquals(reads,data.reads);
                    for (int corner=0; corner<4; corner++) {
                        int u=corner%2, v=corner/2;
                        int a=plane+(2*u-1)*(face.x==0 ? Cell.STEP_X : Cell.STEP_Z);
                        int b=plane+(2*v-1)*(face.y==0 ? Cell.STEP_Y : Cell.STEP_Z);
                        int blocked=switch (face) {
                            case UP, DOWN, SOUTH -> a;
                            case NORTH, WEST, EAST -> b;
                        };
                        int d=(data.flags[a]&data.flags[b]&Cell.BLOCKS_LIGHT)==0 ? a+b-plane : blocked;
                        float avg=(data.ambient[a]+data.ambient[b]+data.ambient[d]+data.ambient[plane])/4;
                        int sum=base;
                        for (int side:new int[]{a,b,d}) sum+=data.light[side]==0 ? base : data.light[side];
                        assertEquals(avg,lighting.brightness(u,v));
                        assertEquals((sum>>2)&0xff00ff,lighting.light(u,v));
                    }
                    lighting.sample(data,cell,face,outer,false);
                    assertEquals(data.light[plane],lighting.light(0,0));
                    assertEquals(1f,lighting.brightness(0,0));
                }
            }
        }
    }

    @Test void directionalFlatLightComesFromTheEmissiveModelAtItsCullingSide() {
        int center=Cell.index(5,5,5);
        var s=new Inputs.Empty() {
            public int flags(int i) { return i==center ? Cell.MODEL : Cell.AIR; }
            public void quads(int i,int mask,ModelSink out) {
                int[] quad=new int[32];
                for (int v=0;v<4;v++) quad[8*v+1]=Float.floatToIntBits(.5f);
                out.quad(com.haikalat.host.renderer.api.asset.Layer.SOLID,Face.UP,quad,-1,1,false,0,0,0,Face.WEST);
                out.quad(com.haikalat.host.renderer.api.asset.Layer.SOLID,Face.UP,quad,-1,1,false,0,0,0);
            }
            public int light(int cell) { return 0; }
            public int flatLight(int origin,int sample) {
                assertEquals(center,origin);
                if (sample==origin) return 0x700080;
                assertEquals(center+Face.WEST.step,sample);
                return 0xf000f0;
            }
        };
        var result=new SectionBuilder().build(s,0,0,0,()->false);
        assertEquals(0xf000f0,result.layers()[0][6]);
        assertEquals(0x700080,result.layers()[0][34]);
    }

    @Test void legacyOccludedDiagonalsUseTheFirstNeighborOfEachFace() {
        int cell=Cell.index(6,6,6);
        var lighting=new Lighting();
        for (Face face:Face.values()) {
            Face first=switch (face) {
                case NORTH, WEST -> Face.UP;
                case EAST -> Face.DOWN;
                case UP -> Face.EAST;
                case SOUTH, DOWN -> Face.WEST;
            };
            var s=new Inputs.Empty() {
                public boolean firstEdgeFallback() { return true; }
                public int flags(int i) { return Cell.BLOCKS_LIGHT; }
                public int light(int i) { return i==cell+first.step ? 0x50 : 0x10; }
            };
            lighting.sample(s,cell,face,false,true);
            int u=first.x>0 ? 0 : 1, v=first.y>0 ? 0 : 1;
            assertEquals(0x20,lighting.light(u,v),face.name());
        }
    }

    @Test void sameLocationInNextSnapshotDoesNotReuseLighting() {
        var lighting = new Lighting();
        var grid = new Grid();
        int cell=Cell.index(0,0,0);
        lighting.sample(grid,cell,Face.EAST,false,false);
        assertEquals(0,lighting.light(0,0));
        grid.light[cell]=0x600070;
        lighting.reset();
        lighting.sample(grid,cell,Face.EAST,false,false);
        assertEquals(0x600070,lighting.light(0,0));
    }

    private static final class Grid extends Inputs.Empty {
        private final int[] flags = new int[Cell.COUNT], light = new int[Cell.COUNT];
        private final float[] ambient = new float[Cell.COUNT];
        private int reads;
        @Override public int flags(int cell) { reads++; return flags[cell]; }
        @Override public int light(int cell) { reads++; return light[cell]; }
        @Override public float ambient(int cell) { reads++; return ambient[cell]; }
    }
}
