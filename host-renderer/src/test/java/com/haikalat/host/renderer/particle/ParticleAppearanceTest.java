package com.haikalat.host.renderer.particle;

import com.haikalat.host.renderer.api.input.ParticleBatch.Color;
import com.haikalat.host.renderer.api.input.ParticleBatch.Facing;
import com.haikalat.host.renderer.api.input.ParticleBatch.Quad;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ParticleAppearanceTest {
    final ParticleAppearance sample = new ParticleAppearance();
    final Quad q = new Quad();

    @Test void flameBrightnessKeepsSkyLightAndSaturatesOnlyBlockLight() {
        assertEquals(0x00900020,ParticleAppearance.flameLight(0x00900020,0));
        assertEquals(0x00900098,ParticleAppearance.flameLight(0x00900020,.5f));
        assertEquals(0x009000f0,ParticleAppearance.flameLight(0x00900020,1));
        assertEquals(0x00000000,ParticleAppearance.flameLight(0,-1));
        assertEquals(.5f,ParticleAppearance.flameSize(1,1));
        assertEquals(.875f,ParticleAppearance.flameSize(1,.5f));
    }

    @Test void explosionAndTwinkleUseSimulationTime() {
        q.facing=Facing.CAMERA;
        q.color=Color.FLASH;
        q.age=1;
        assertEquals(153,sample.color(q,0)>>>24);
        q.twinkle=true;
        q.lifetime=30;
        for (q.age=0;q.age<30;q.age++) {
            int expected = q.age < 10 || (q.age+30)/3%2 == 0 ? 1 : 0;
            assertEquals(expected, ParticleAppearance.planes(q));
        }
    }

    @Test void gradientAndAlphaNeverAccumulateAcrossFrames() {
        q.color=Color.TRANSITION;
        q.red=q.endBlue=q.alpha=1;
        q.lifetime=9;
        q.age=5;
        assertEquals(0xff7f007f,sample.color(q,0));
        assertEquals(0xff7f007f,sample.color(q,0));
        assertEquals(1,q.red);
        q.color=Color.LIFETIME;
        q.startAlpha=1;
        q.startTime=.25f;
        q.endTime=.75f;
        q.lifetime=10;
        assertEquals(127,sample.color(q,0)>>>24);
        q.age=8;
        assertEquals(0,sample.color(q,0)>>>24);
        q.age=1;
        assertEquals(255,sample.color(q,0)>>>24);
    }

    @Test void orientedEffectsDrawTwoPlanesAndRespectDelay() {
        q.facing=Facing.SHRIEK;
        q.delay=1;
        assertEquals(0,ParticleAppearance.planes(q));
        q.delay=0;
        var rotation=new Quaternionf();
        for (Facing facing : new Facing[]{Facing.SHRIEK,Facing.VIBRATION}) {
            q.facing=facing;
            assertEquals(2,ParticleAppearance.planes(q));
            ParticleAppearance.rotation(q,null,.5f,0,rotation);
            var first = rotation.transform(new Vector3f(0,0,1));
            ParticleAppearance.rotation(q,null,.5f,1,rotation);
            var second = rotation.transform(new Vector3f(0,0,1));
            assertEquals(1,first.length(),1e-5);
            assertEquals(1,second.length(),1e-5);
            assertTrue(first.dot(second)<-.8f);
        }
    }
}
