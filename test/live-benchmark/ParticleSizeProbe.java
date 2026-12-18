package com.haikalat.check.performance.mixin;

import net.minecraft.client.particle.SingleQuadParticle;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(SingleQuadParticle.class)
public interface ParticleSizeProbe {
    @Accessor("quadSize") void hostperf$size(float size);
}
