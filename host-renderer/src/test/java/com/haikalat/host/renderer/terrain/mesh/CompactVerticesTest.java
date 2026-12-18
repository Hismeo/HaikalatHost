package com.haikalat.host.renderer.terrain.mesh;

import com.haikalat.host.renderer.api.asset.Layer;
import com.haikalat.host.renderer.api.input.SectionInput.VertexSink;
import com.haikalat.host.renderer.resource.mesh.VertexFormat;
import com.haikalat.host.renderer.terrain.Inputs;
import org.junit.jupiter.api.Test;
import java.nio.ByteOrder;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class CompactVerticesTest {
    @Test void normalHalfValuesAndFullColorUvAndLightRoundTripExactly() {
        assumeTrue(ByteOrder.nativeOrder()==ByteOrder.LITTLE_ENDIAN);
        assertEquals(CompactVertices.WORDS*4, VertexFormat.COMPACT_BYTES);
        assertEquals(SectionMesh.WORDS*4, VertexFormat.BYTES);
        var random = new Random(307);
        int[] data=new int[7];
        for (int bits=0;bits<=65535;bits++) {
            int abs=bits&32767;
            if ((abs>0 && abs<1024) || abs>=31744) continue;
            int pos=Float.floatToRawIntBits(Float.float16ToFloat((short)bits));
            data[0]=data[1]=data[2]=pos;
            data[3]=random.nextInt();
            data[4]=random.nextInt();
            data[5]=random.nextInt();
            data[6]=random.nextInt()&0x00ff00ff;
            if (data[6] == 0x00fb00ff) data[6]--;
            int[] packed=CompactVertices.pack(data,7);
            assertNotNull(packed);
            assertEquals(bits|(bits<<16),packed[0]);
            assertEquals(bits|((data[6]&255)<<16)|((data[6]&0xff0000)<<8),packed[1]);
            assertEquals(data[3],packed[2]);
            assertEquals(data[4],packed[3]);
            assertEquals(data[5],packed[4]);
        }
    }

    @Test void unsupportedGeometryRejectsTheWholeLayerWithoutRoundingOrMutatingSource() {
        for (float bad : new float[]{Math.nextUp(1f),.1f,Float.MIN_VALUE,0x1p-15f,65536f,-65536f,
                Float.POSITIVE_INFINITY,Float.NEGATIVE_INFINITY,Float.NaN}) {
            for (int axis=0;axis<3;axis++) {
                int[] data=new int[28];
                data[21+axis]=Float.floatToRawIntBits(bad);
                int[] copy=data.clone();
                assertNull(CompactVertices.pack(data,28));
                assertArrayEquals(copy,data);
            }
        }
        for (int badLight : new int[]{256,0x01000000,0x00fb00ff,-1}) {
            int[] data=new int[28];
            data[27]=badLight;
            assertNull(CompactVertices.pack(data,28));
        }
    }

    @Test void outliersRetainSourceBitsAndDoNotTurnIntoDrawableQuads() {
        assumeTrue(ByteOrder.nativeOrder()==ByteOrder.LITTLE_ENDIAN);
        int n = Layer.CUTOUT.ordinal();
        var source = new Inputs.Empty() {
            @Override public void extras(VertexSink out) {
                var rand = new Random(251);
                for (int i=0;i<4*160;i++) {
                    float x = i%5==0 ? Float.intBitsToFloat(1+rand.nextInt(0x7f7ffffe)) : (i-120)*.0625f;
                    int light = rand.nextInt() & 0x00ff00ff;
                    out.vertex(Layer.CUTOUT,x,-0f,16,rand.nextInt(),rand.nextFloat(),rand.nextFloat(),
                            light==0x00fb00ff ? 0 : light);
                }
            }
        };
        var mesh = new SectionBuilder(true,false).build(source,0,0,0,()->false);
        var raw = new SectionBuilder().build(source,0,0,0,()->false).layers()[n];
        assertTrue(mesh.compact(n));
        assertEquals(160,mesh.quads(n));
        assertEquals(180,mesh.reservedQuads(n));
        int[] data = mesh.layers()[n];
        int tail = 160*20;
        for (int i=0,j=0; i<raw.length; i+=7,j+=5) {
            int light = data[j+1] >>> 16;
            if (light==0xfbff) {
                assertEquals(tail,j+data[j]);
                for (int k=0;k<3;k++) assertEquals(raw[i+k],data[tail++]);
                light = data[j+1] & 0xffff;
            } else {
                for (int k=0;k<3;k++) {
                    short half = (short)(data[j+k/2] >>> (k%2*16));
                    assertEquals(raw[i+k],Float.floatToRawIntBits(Float.float16ToFloat(half)));
                }
            }
            assertEquals(raw[i+6],(light&255) | ((light&0xff00)<<8));
            for (int k=0;k<3;k++) assertEquals(raw[i+3+k],data[j+2+k]);
        }
        assertEquals(160*20+128*3,tail);
        assertEquals(mesh.bytes(),data.length*4);
    }

    @Test void sparsePackingRejectsNonFiniteOrLargerLayers() {
        var data = new int[28*512];
        for (int special : new int[]{0x7f800000,0xff800000,0x7fa12345}) {
            data[0]=special;
            assertNull(CompactVertices.pack(data,data.length));
        }
        for (int i=0;i<data.length;i+=7) data[i] = Float.floatToRawIntBits(.1f);
        assertNull(CompactVertices.pack(data,data.length));
    }

    @Test void mixedLayerStorageKeepsBoundsAndTransparentQuadsInOriginalCoordinates() {
        assumeTrue(ByteOrder.nativeOrder()==ByteOrder.LITTLE_ENDIAN);
        var source = new Inputs.Empty() {
            @Override public void extras(VertexSink out) {
                for (Layer layer:Layer.values()) {
                    for (int i=0;i<4;i++) {
                        float z = layer==Layer.CUTOUT && i==3 ? 16.1f : 2;
                        out.vertex(layer,i-.25f,i+.25f,z,0xffab3fad,.1f,.236f,0x00a10042);
                    }
                }
            }
        };
        var builder=new SectionBuilder(true, true);
        var result=builder.build(source,0,0,0,()->false);
        assertEquals(3*4*20+2*4*28,result.bytes());
        assertEquals(-.25f,result.bounds().minX);
        assertEquals(3.25f,result.bounds().maxY);
        assertEquals(16.1f,result.bounds().maxZ);
        var original=new SectionBuilder().build(source,0,0,0,()->false);
        assertNull(original.bounds());
        for (Layer layer:Layer.values()) {
            int n=layer.ordinal();
            assertEquals(1,result.quads(n));
            boolean compact = layer!=Layer.TRANSLUCENT && layer!=Layer.CUTOUT;
            assertEquals(compact,result.compact(n));
            if (!compact) assertArrayEquals(original.layers()[n],result.layers()[n]);
        }
        assertEquals(0,builder.build(new Inputs.Empty(),0,0,0,()->false).compactMask());
    }
}
