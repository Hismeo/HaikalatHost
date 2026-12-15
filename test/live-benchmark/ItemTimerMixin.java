package com.haikalat.check.performance.mixin;

import com.haikalat.check.performance.LiveProbe;
import net.minecraft.client.renderer.entity.ItemRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import static com.haikalat.check.performance.LiveProbe.Preparation.*;

@Mixin(ItemRenderer.class)
abstract class ItemTimerMixin {
    @Inject(method = "render", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/entity/ItemRenderer;renderModelLists(Lnet/minecraft/client/resources/model/BakedModel;Lnet/minecraft/world/item/ItemStack;IILcom/mojang/blaze3d/vertex/PoseStack;Lcom/mojang/blaze3d/vertex/VertexConsumer;)V"))
    private void hostperf$itemStart(CallbackInfo ci) { LiveProbe.terrainPreparation(ITEM_MODELS, true); }

    @Inject(method = "render", at = @At(value = "INVOKE", shift = At.Shift.AFTER, target =
            "Lnet/minecraft/client/renderer/entity/ItemRenderer;renderModelLists(Lnet/minecraft/client/resources/model/BakedModel;Lnet/minecraft/world/item/ItemStack;IILcom/mojang/blaze3d/vertex/PoseStack;Lcom/mojang/blaze3d/vertex/VertexConsumer;)V"))
    private void hostperf$itemEnd(CallbackInfo ci) { LiveProbe.terrainPreparation(ITEM_MODELS, false); }
}
