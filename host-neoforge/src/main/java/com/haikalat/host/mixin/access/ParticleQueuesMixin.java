package com.haikalat.host.mixin.access;

import com.haikalat.host.minecraft.access.ParticleQueues;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.client.particle.ParticleRenderType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import java.util.Map;
import java.util.Queue;

@Mixin(ParticleEngine.class)
public interface ParticleQueuesMixin extends ParticleQueues {
    @Override @Accessor("particles") Map<ParticleRenderType, Queue<Particle>> host$queues();
}
