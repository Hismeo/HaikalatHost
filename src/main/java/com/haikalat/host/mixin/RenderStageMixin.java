package com.haikalat.host.mixin;

import com.haikalat.host.integration.ClientRenderRuntime;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.culling.Frustum;
import net.neoforged.neoforge.client.ClientHooks;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;

/** The RenderType overload delegates here. AFTER_LEVEL is dispatched outside LevelRenderer. */
@Mixin(value = ClientHooks.class, remap = false)
abstract class RenderStageMixin {
    @WrapMethod(method = "dispatchRenderStage(Lnet/neoforged/neoforge/client/event/RenderLevelStageEvent$Stage;"
            + "Lnet/minecraft/client/renderer/LevelRenderer;Lcom/mojang/blaze3d/vertex/PoseStack;"
            + "Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;ILnet/minecraft/client/Camera;"
            + "Lnet/minecraft/client/renderer/culling/Frustum;)V")
    private static void haikalatHost$stage(RenderLevelStageEvent.Stage stage, LevelRenderer level, PoseStack stack,
                                           Matrix4f view, Matrix4f projection, int ticks, Camera camera, Frustum frustum,
                                           Operation<Void> original) {
        if (level instanceof ClientRenderRuntime.Access access && RenderSystem.isOnRenderThread()) {
            access.haikalatHost$runtime().external(Minecraft.getInstance(),
                    () -> original.call(stage, level, stack, view, projection, ticks, camera, frustum));
        } else {
            original.call(stage, level, stack, view, projection, ticks, camera, frustum);
        }
    }
}
