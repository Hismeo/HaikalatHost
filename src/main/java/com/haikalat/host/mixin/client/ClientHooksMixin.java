package com.haikalat.host.mixin.client;

import com.haikalat.host.client.Blaze3dRenderStage;
import com.haikalat.host.client.RenderStage;
import com.haikalat.host.client.RenderView;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.Minecraft;
import net.neoforged.bus.api.Event;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.ClientHooks;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(value = ClientHooks.class, remap = false)
abstract class ClientHooksMixin {
    @WrapOperation(method = "dispatchRenderStage(Lnet/neoforged/neoforge/client/event/RenderLevelStageEvent$Stage;Lnet/minecraft/client/renderer/LevelRenderer;Lcom/mojang/blaze3d/vertex/PoseStack;Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;ILnet/minecraft/client/Camera;Lnet/minecraft/client/renderer/culling/Frustum;)V",
            at = @At(value = "INVOKE", target = "Lnet/neoforged/bus/api/IEventBus;post(Lnet/neoforged/bus/api/Event;)Lnet/neoforged/bus/api/Event;"))
    private static Event haikalathost$worldStage(IEventBus bus, Event event, Operation<Event> original) {
        var world = (RenderLevelStageEvent) event;
        if (world.getStage() != RenderLevelStageEvent.Stage.AFTER_PARTICLES || !RenderStage.isAvailable()
                || !RenderStage.AFTER_PARTICLES.hasListeners()) {
            return original.call(bus, event);
        }
        // Both transparency paths have drained the stock entity buffers by AFTER_PARTICLES.
        var buffers = Minecraft.getInstance().renderBuffers().bufferSource();
        var view = new RenderView(world.getProjectionMatrix(), world.getModelViewMatrix(), world.getCamera().getPosition());
        return Blaze3dRenderStage.handoff(RenderStage.AFTER_PARTICLES, view, buffers, buffers::endBatch,
                () -> original.call(bus, event));
    }
}
