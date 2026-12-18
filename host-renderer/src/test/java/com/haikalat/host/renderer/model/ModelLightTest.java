package com.haikalat.host.renderer.model;

import com.haikalat.host.renderer.resource.material.ModelLight;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ModelLightTest {
    @Test void directionDoesNotChangeLightmapCoordinates() {
        var random = new java.util.Random(127);
        for (int i=0; i<10000; i++) {
            int light=random.nextInt() & ModelLight.LIGHT_MASK;
            int word=ModelLight.pack(light,random.nextFloat(-1,1),random.nextFloat(-1,1),random.nextFloat(-1,1),false);
            assertEquals(light,word & ModelLight.LIGHT_MASK);
            assertTrue(level(word)>=.39999 && level(word)<=1);
        }
    }

    @Test void daylightAndNetherDirectionsAreDistinct() {
        assertEquals(1f,level(ModelLight.pack(0,0,1,0,false)),1e-5);
        assertEquals(.4f,level(ModelLight.pack(0,0,-1,0,false)),1e-5);
        assertEquals(.4f+.6f/Math.sqrt(1.53),level(ModelLight.pack(0,0,-1,0,true)),1e-5);
        assertEquals(.4f+.12f/Math.sqrt(1.53),level(ModelLight.pack(0,1,0,0,false)),1e-5);
        assertEquals(1,level(0xf000f0));
    }

    @Test void preserveLowBitsOfBrightnessWithoutUsingLightmapFractionBitsAsShading() {
        assertEquals(1f,level(0x006d00ff));
        float d=1f/(float)Math.sqrt(.2f*.2f+1f+.7f*.7f);
        for (int i=1;i<=127;i++) {
            float v=i*(1f/127);
            float expected=.4f+.6f*(.2f*d*v);
            // Use a point inside the signed-byte bin. Its lower edge can round into the previous bin.
            float input=Math.min(1f,(i+.25f)/127f);
            assertEquals(expected,level(ModelLight.pack(0x006d00ff,input,0,0,false)));
        }
    }

    private static float level(int word) {
        int hi = word & 0xff00 | word>>>8 & 0xff0000;
        int lo = word & 15 | word>>>12 & 0xf0;
        return hi==0 ? 1f : Float.intBitsToFloat(0x3f800100 - (hi | lo));
    }
}
