package com.haikalat.check.performance.mixin;

import com.haikalat.check.performance.LiveProbe;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import static com.haikalat.check.performance.LiveProbe.Preparation.*;

@Mixin(LivingEntityRenderer.class)
abstract class ModelTimerMixin {
    @Inject(method = "render", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/model/EntityModel;renderToBuffer(Lcom/mojang/blaze3d/vertex/PoseStack;Lcom/mojang/blaze3d/vertex/VertexConsumer;III)V"))
    private void hostperf$baseStart(CallbackInfo ci) { LiveProbe.terrainPreparation(BASE_MODEL, true); }

    @Inject(method = "render", at = @At(value = "INVOKE", shift = At.Shift.AFTER, target =
            "Lnet/minecraft/client/model/EntityModel;renderToBuffer(Lcom/mojang/blaze3d/vertex/PoseStack;Lcom/mojang/blaze3d/vertex/VertexConsumer;III)V"))
    private void hostperf$baseEnd(CallbackInfo ci) { LiveProbe.terrainPreparation(BASE_MODEL, false); }

    @Inject(method = "render", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/entity/layers/RenderLayer;render(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;ILnet/minecraft/world/entity/Entity;FFFFFF)V"))
    private void hostperf$featuresStart(CallbackInfo ci) { LiveProbe.terrainPreparation(ENTITY_LAYERS, true); }

    @Inject(method = "render", at = @At(value = "INVOKE", shift = At.Shift.AFTER, target =
            "Lnet/minecraft/client/renderer/entity/layers/RenderLayer;render(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;ILnet/minecraft/world/entity/Entity;FFFFFF)V"))
    private void hostperf$featuresEnd(CallbackInfo ci) { LiveProbe.terrainPreparation(ENTITY_LAYERS, false); }
}
