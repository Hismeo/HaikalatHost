package com.haikalat.check.compat;

import com.haikalat.check.compat.mixin.ProbeParticlesMixin;
import net.minecraft.client.Minecraft;
import pigcart.particlerain.particle.CustomParticle;
import java.util.*;

final class WeatherScenario {
    static Map<String,Integer> count(Minecraft mc) {
        var counts = new LinkedHashMap<String,Integer>();
        for (var queue : ((ProbeParticlesMixin)mc.particleEngine).compatprobe$particles().values()) {
            for (var particle : queue) {
                String key = particle.getClass().getSimpleName();
                if (particle instanceof CustomParticle custom) key += "/" + custom.data.id;
                counts.merge(key,1,Integer::sum);
            }
        }
        return counts;
    }
}
