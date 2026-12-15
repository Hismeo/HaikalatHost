package com.haikalat.host.mixin;

import com.haikalat.host.integration.HostOptions;
import com.haikalat.host.renderer.particle.BillboardCorners;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.logging.LogUtils;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.DustParticle;
import net.minecraft.client.particle.EndRodParticle;
import net.minecraft.client.particle.FlameParticle;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.particle.SmokeParticle;
import org.joml.Quaternionf;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(SingleQuadParticle.class)
abstract class ParticleBatchMixin extends Particle {
    @Unique private static boolean haikalatHost$reportedBillboards;

    protected ParticleBatchMixin(ClientLevel level, double x, double y, double z) {
        super(level, x, y, z);
    }

    // Intercept after stock size, UV and lighting lookups. On rejection the original
    // four vertices still run with those very same arguments and in the original order.
    @Inject(method = "renderRotatedQuad(Lcom/mojang/blaze3d/vertex/VertexConsumer;Lorg/joml/Quaternionf;FFFF)V",
            at = @At(value = "INVOKE", ordinal = 0, target =
                    "Lnet/minecraft/client/particle/SingleQuadParticle;renderVertex(Lcom/mojang/blaze3d/vertex/VertexConsumer;Lorg/joml/Quaternionf;FFFFFFFFI)V"),
            cancellable = true)
    private void haikalatHost$writeQuad(VertexConsumer consumer, Quaternionf rotation, float x, float y, float z,
                                        float tick, CallbackInfo ci, @Local(ordinal = 4) float size,
                                        @Local(ordinal = 5) float u0, @Local(ordinal = 6) float u1,
                                        @Local(ordinal = 7) float v0, @Local(ordinal = 8) float v1,
                                        @Local(ordinal = 0) int light) {
        if (consumer.getClass() != BufferBuilder.class || !(consumer instanceof BillboardCorners.Target target)
                || !RenderSystem.isOnRenderThread()) return;
        Class<?> type = getClass();
        if (type != FlameParticle.class && type != SmokeParticle.class && type != EndRodParticle.class
                && type != DustParticle.class) return;
        if (target.haikalatHost$billboard(rotation, x, y, z, size, u0, u1, v0, v1,
                BillboardCorners.rgba(rCol, gCol, bCol, alpha), light)) {
            ci.cancel();
            if (HostOptions.DIAGNOSTICS && !haikalatHost$reportedBillboards) {
                haikalatHost$reportedBillboards = true;
                LogUtils.getLogger().info("Haikalat stock particle quad stream active");
            }
        }
    }
}
