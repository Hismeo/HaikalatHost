package com.haikalat.check.performance.mixin;

import net.minecraft.client.particle.DustColorTransitionParticle;
import org.joml.Vector3f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(DustColorTransitionParticle.class)
public interface ParticleColorProbe {
    @Accessor("fromColor") Vector3f hostperf$from();
    @Accessor("toColor") Vector3f hostperf$to();
}
