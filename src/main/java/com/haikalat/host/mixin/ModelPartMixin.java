package com.haikalat.host.mixin;

import com.haikalat.host.renderer.entity.LeafTransform;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import it.unimi.dsi.fastutil.objects.Object2ObjectArrayMap;
import net.minecraft.client.model.geom.ModelPart;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;
import java.util.Map;

@Mixin(ModelPart.class)
abstract class ModelPartMixin {
    @Shadow @Final private List<ModelPart.Cube> cubes;
    @Shadow @Final private Map<String, ModelPart> children;
    @Unique private List<ModelPart.Cube> haikalatHost$stock;
    @Unique private PoseStack.Pose haikalatHost$spare;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void haikalatHost$inspect(CallbackInfo ci) {
        if (LeafTransform.stockCubes(cubes)) haikalatHost$stock = cubes;
    }

    // ModelPart.visit, custom cubes and child traversal can expose a Pose. Never lend into those paths.
    @WrapOperation(method = "render(Lcom/mojang/blaze3d/vertex/PoseStack;Lcom/mojang/blaze3d/vertex/VertexConsumer;III)V",
            at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/vertex/PoseStack;pushPose()V"))
    private void haikalatHost$push(PoseStack stack, Operation<Void> original,
                                   @Local(argsOnly = true) VertexConsumer consumer,
                                   @Share("leaf") LocalRef<PoseStack.Pose> loan) {
        if (cubes != haikalatHost$stock || children.getClass() != Object2ObjectArrayMap.class || !children.isEmpty()
                || stack.getClass() != PoseStack.class || consumer == null || consumer.getClass() != BufferBuilder.class
                || !RenderSystem.isOnRenderThread()) {
            original.call(stack);
            return;
        }
        var parent = stack.last();
        var spare = haikalatHost$spare;
        haikalatHost$spare = null;
        var owner = (LeafTransform) stack;
        if (spare != null) owner.haikalatHost$offer(spare);
        try {
            original.call(stack);
        } finally {
            if (spare != null) owner.haikalatHost$offer(null);
        }
        if (stack.last() != parent && (spare == null || stack.last() == spare)) loan.set(stack.last());
    }

    @WrapOperation(method = "render(Lcom/mojang/blaze3d/vertex/PoseStack;Lcom/mojang/blaze3d/vertex/VertexConsumer;III)V",
            at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/vertex/PoseStack;popPose()V"))
    private void haikalatHost$pop(PoseStack stack, Operation<Void> original,
                                  @Share("leaf") LocalRef<PoseStack.Pose> loan) {
        var pose = loan.get();
        boolean ours = pose != null && pose == stack.last();
        original.call(stack);
        if (ours && pose != stack.last()) haikalatHost$spare = pose;
    }
}
