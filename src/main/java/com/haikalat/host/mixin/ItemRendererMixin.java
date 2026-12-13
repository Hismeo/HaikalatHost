package com.haikalat.host.mixin;

import com.haikalat.host.renderer.entity.ItemQuadInputs;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.entity.ItemRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(ItemRenderer.class)
abstract class ItemRendererMixin {
    @Unique private final ItemQuadInputs haikalatHost$itemInputs = new ItemQuadInputs();

    @WrapOperation(method = "renderQuadList", at = @At(value = "INVOKE", target =
            "Lcom/mojang/blaze3d/vertex/VertexConsumer;putBulkData(Lcom/mojang/blaze3d/vertex/PoseStack$Pose;Lnet/minecraft/client/renderer/block/model/BakedQuad;FFFFIIZ)V"))
    private void haikalatHost$emitItemQuad(VertexConsumer consumer, PoseStack.Pose pose, BakedQuad quad,
                                         float red, float green, float blue, float alpha, int light, int overlay,
                                         boolean readExistingColor, Operation<Void> original) {
        if (!haikalatHost$itemInputs.emit(consumer, pose, quad, red, green, blue, alpha, light, overlay, readExistingColor)) {
            original.call(consumer, pose, quad, red, green, blue, alpha, light, overlay, readExistingColor);
        }
    }
}
