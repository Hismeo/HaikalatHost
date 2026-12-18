package com.haikalat.check.performance.mixin;

import java.util.Map;
import java.util.Queue;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.client.particle.ParticleRenderType;
import net.minecraft.core.particles.ParticleOptions;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(ParticleEngine.class)
public interface ParticleEngineProbe {
    @Accessor("particles")
    Map<ParticleRenderType,Queue<Particle>> hostperf$queues();

    @Invoker("makeParticle")
    Particle hostperf$make(ParticleOptions data,double x,double y,double z,double vx,double vy,double vz);
}
