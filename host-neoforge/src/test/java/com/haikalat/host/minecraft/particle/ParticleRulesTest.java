package com.haikalat.host.minecraft.particle;

import com.haikalat.host.renderer.api.input.ParticleBatch;
import net.minecraft.client.particle.ParticleRenderType;
import net.minecraft.client.particle.TextureSheetParticle;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ParticleRulesTest {
    private static class Simple extends TextureSheetParticle {
        Simple() { super(null,0,0,0); }
        @Override public void tick() { }
        @Override public ParticleRenderType getRenderType() { return ParticleRenderType.PARTICLE_SHEET_TRANSLUCENT; }
    }
    private static class Indirect extends Simple {}
    private abstract static class ModLight extends TextureSheetParticle {
        ModLight() { super(null,0,0,0); }
        @Override protected int getLightColor(float tick) { return 240; }
    }
    private abstract static class ModUV extends TextureSheetParticle {
        ModUV() { super(null,0,0,0); }
        @Override protected float getU0() { return 0; }
    }

    @Test void inheritedSpriteRenderingCanStayInTheHostRun() {
        var rule=ParticleRules.simpleSprite(Simple.class);
        assertEquals(ParticleBatch.Size.FIXED,rule.size());
        assertEquals(ParticleBatch.Light.CUSTOM,rule.light());
        assertSame(ParticleRules.EXTERNAL,ParticleRules.TYPES.get(Simple.class));
    }

    @Test void unknownHierarchyOrCustomSamplingPreservesTheNativeCallback() {
        for (var type:new Class<?>[]{Indirect.class,ModLight.class,ModUV.class})
            assertSame(ParticleRules.EXTERNAL,ParticleRules.simpleSprite(type));
    }

    @Test void theAgeGateOnlyAffectsVerifiedAfterSpawnRoutes() {
        for (var size : new ParticleBatch.Size[]{ParticleBatch.Size.FLAME,ParticleBatch.Size.GROW}) {
            var jetpack=new ParticleRules(size,ParticleBatch.Light.CUSTOM,true);
            assertFalse(jetpack.draws(-1));
            assertFalse(jetpack.draws(0));
            assertTrue(jetpack.draws(1));
            assertTrue(new ParticleRules(size,ParticleBatch.Light.CUSTOM,false).draws(0));
        }
    }
}
