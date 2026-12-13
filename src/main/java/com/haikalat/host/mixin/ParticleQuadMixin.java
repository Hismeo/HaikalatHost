package com.haikalat.host.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Camera;
import net.minecraft.client.particle.DustParticle;
import net.minecraft.client.particle.EndRodParticle;
import net.minecraft.client.particle.FlameParticle;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.particle.SmokeParticle;
import org.joml.Quaternionf;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Reuse only the temporary rotation of audited stock billboard implementations. */
@Mixin(SingleQuadParticle.class)
abstract class ParticleQuadMixin {
    @Unique private Quaternionf haikalatHost$rotation;

    @WrapOperation(method = "render", at = @At(value = "NEW", target = "()Lorg/joml/Quaternionf;"))
    private Quaternionf haikalatHost$borrow(Operation<Quaternionf> original,
                                           @Local(argsOnly = true) VertexConsumer buffer) {
        if (buffer.getClass() != BufferBuilder.class || !RenderSystem.isOnRenderThread()
                || haikalatHost$rotation == null) return original.call();
        // No outstanding reference is shared with a recursive render. On failure drop the loan.
        Quaternionf rotation = haikalatHost$rotation;
        haikalatHost$rotation = null;
        return rotation.identity();
    }

    @Inject(method = "render", at = @At("RETURN"))
    private void haikalatHost$return(VertexConsumer buffer, Camera camera, float partialTick,
                                     CallbackInfo ci, @Local Quaternionf rotation) {
        if (buffer.getClass() != BufferBuilder.class || !RenderSystem.isOnRenderThread()) return;
        Class<?> type = getClass();
        // Their stock facing mode and renderRotatedQuad pass only primitive components to the consumer.
        if (type == FlameParticle.class || type == SmokeParticle.class || type == EndRodParticle.class
                || type == DustParticle.class) haikalatHost$rotation = rotation;
    }
}
