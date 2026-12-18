package com.haikalat.host.minecraft.access;

import net.minecraft.world.entity.LivingEntity;

public interface LivingAccess {
    float host$bob(LivingEntity entity,float tick);
    float host$flip(LivingEntity entity);
    boolean host$shaking(LivingEntity entity);
    float host$whiten(LivingEntity entity,float tick);
}
