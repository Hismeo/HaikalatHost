package com.haikalat.host.mixin;

import com.haikalat.host.integration.HostOptions;
import com.haikalat.host.renderer.entity.CubeGeometry;
import com.haikalat.host.renderer.entity.CubeTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.logging.LogUtils;
import net.minecraft.client.model.geom.ModelPart;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.lang.invoke.MethodHandles;

@Mixin(ModelPart.Cube.class)
abstract class CubeBatchMixin {
    @Unique private static final CubeGeometry.Layout haikalatHost$layout = CubeGeometry.Layout.link(MethodHandles.lookup());
    @Unique private static boolean haikalatHost$reportedCubes;
    @Unique private CubeGeometry haikalatHost$shape;
    @Unique private boolean haikalatHost$unsupported;

    @Inject(method = "compile", at = @At("HEAD"), cancellable = true)
    private void haikalatHost$compile(PoseStack.Pose pose, VertexConsumer consumer, int light, int overlay, int color,
                                      CallbackInfo ci) {
        if (haikalatHost$unsupported || haikalatHost$layout == null || ((Object) this).getClass() != ModelPart.Cube.class
                || consumer.getClass() != BufferBuilder.class || !(consumer instanceof CubeTarget target)
                || pose.getClass() != PoseStack.Pose.class || pose.pose().getClass() != Matrix4f.class
                || pose.normal().getClass() != Matrix3f.class || !RenderSystem.isOnRenderThread()) return;
        if (haikalatHost$shape == null) haikalatHost$shape = haikalatHost$layout.read(this);
        if (haikalatHost$shape == null || !haikalatHost$shape.current()) {
            haikalatHost$shape = null;
            haikalatHost$unsupported = true;
            return;
        }
        if (target.haikalatHost$writeCube(haikalatHost$shape, pose, light, overlay, color)) {
            ci.cancel();
            if (HostOptions.DIAGNOSTICS && !haikalatHost$reportedCubes) {
                haikalatHost$reportedCubes = true;
                LogUtils.getLogger().info("Haikalat shared cube corners active");
            }
        }
    }
}
