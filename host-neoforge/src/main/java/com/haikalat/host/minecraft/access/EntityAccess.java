package com.haikalat.host.minecraft.access;

import net.minecraft.world.entity.Entity;

public interface EntityAccess {
    boolean host$name(Entity entity);
    float host$radius(Entity entity);
    float host$shadow();
}
