package com.haikalat.check.compat.mixin;

import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.client.particle.ParticleRenderType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import java.util.Map;
import java.util.Queue;

@Mixin(ParticleEngine.class)
public interface ProbeParticlesMixin {
    @Accessor("particles")
    Map<ParticleRenderType, Queue<Particle>> compatprobe$particles();
}
