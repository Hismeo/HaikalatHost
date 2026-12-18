package com.haikalat.host.minecraft.access;

import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleRenderType;
import java.util.Map;
import java.util.Queue;

public interface ParticleQueues {
    Map<ParticleRenderType, Queue<Particle>> host$queues();
}
