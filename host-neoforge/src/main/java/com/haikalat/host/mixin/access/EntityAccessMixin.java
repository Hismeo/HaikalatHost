package com.haikalat.host.mixin.access;

import com.haikalat.host.minecraft.access.EntityAccess;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(EntityRenderer.class)
public interface EntityAccessMixin extends EntityAccess {
    @Override @Invoker("shouldShowName") boolean host$name(Entity entity);
    @Override @Invoker("getShadowRadius") float host$radius(Entity entity);
    @Override @Accessor("shadowStrength") float host$shadow();
}
