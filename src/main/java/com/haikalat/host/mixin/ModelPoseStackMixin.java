package com.haikalat.host.mixin;

import com.haikalat.host.integration.HostOptions;
import com.haikalat.host.renderer.entity.LeafTransform;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.logging.LogUtils;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/** The original push/pop still operate on the original stack. Every unrelated push allocates normally. */
@Mixin(PoseStack.class)
abstract class ModelPoseStackMixin implements LeafTransform {
    @Unique private PoseStack.Pose haikalatHost$destination;
    @Unique private Object[] haikalatHost$copyArgs;
    @Unique private static boolean haikalatHost$reportedPose;

    @Override public void haikalatHost$offer(PoseStack.Pose destination) {
        haikalatHost$destination = destination;
    }

    @WrapOperation(method = "pushPose", at = @At(value = "NEW",
            target = "(Lcom/mojang/blaze3d/vertex/PoseStack$Pose;)Lcom/mojang/blaze3d/vertex/PoseStack$Pose;"))
    private PoseStack.Pose haikalatHost$copy(PoseStack.Pose parent, Operation<PoseStack.Pose> original) {
        var destination = haikalatHost$destination;
        if (destination == null) {
            // Operation.call is varargs. Ordinary pushes outnumber leaf draws in some
            // renderers. Keep the allocating vanilla constructor and other wrappers,
            // but do not add a one-element Object[] for every unrelated push.
            var args = haikalatHost$copyArgs;
            if (args == null) haikalatHost$copyArgs = args = new Object[1];
            if (args[0] != null) return original.call(parent); // nested push
            args[0] = parent;
            try {
                return original.call(args);
            } finally {
                args[0] = null;
            }
        }
        haikalatHost$destination = null;
        destination.pose().set(parent.pose());
        destination.normal().set(parent.normal());
        ((ModelPoseAccessor) (Object) destination).haikalatHost$trustedNormals(
                ((ModelPoseAccessor) (Object) parent).haikalatHost$trustedNormals());
        if (HostOptions.DIAGNOSTICS && !haikalatHost$reportedPose) {
            haikalatHost$reportedPose = true;
            LogUtils.getLogger().info("Haikalat model leaf: reused private pose and normal matrices");
        }
        return destination;
    }
}
