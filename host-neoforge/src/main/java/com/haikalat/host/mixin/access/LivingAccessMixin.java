package com.haikalat.host.mixin.access;

import com.haikalat.host.minecraft.access.LivingAccess;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(LivingEntityRenderer.class)
public interface LivingAccessMixin extends LivingAccess {
    @Override @Invoker("getBob") float host$bob(LivingEntity entity,float tick);
    @Override @Invoker("getFlipDegrees") float host$flip(LivingEntity entity);
    @Override @Invoker("isShaking") boolean host$shaking(LivingEntity entity);
    @Override @Invoker("getWhiteOverlayProgress") float host$whiten(LivingEntity entity,float tick);
}
