package com.haikalat.host.mixin;

import com.haikalat.host.renderer.entity.ItemQuadInputs;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.VertexConsumer;
import org.joml.Vector3f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Keep NeoForge's original per-vertex baked lighting and normal hooks intact. */
@Mixin(VertexConsumer.class)
interface ItemNormalMixin {
    @WrapOperation(method = "putBulkData(Lcom/mojang/blaze3d/vertex/PoseStack$Pose;Lnet/minecraft/client/renderer/block/model/BakedQuad;[FFFFF[IIZ)V",
            at = @At(value = "NEW", target = "()Lorg/joml/Vector3f;", ordinal = 0))
    private Vector3f haikalatHost$itemNormal(Operation<Vector3f> original,
                                             @Local(argsOnly = true) float[] brightness, @Local(argsOnly = true) int[] light) {
        if (this instanceof ItemQuadInputs.Target target) {
            Vector3f normal = target.haikalatHost$takeNormal(brightness, light);
            if (normal != null) return normal;
        }
        return original.call();
    }
}
