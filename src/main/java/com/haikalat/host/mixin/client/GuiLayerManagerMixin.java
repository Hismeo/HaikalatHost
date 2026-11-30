package com.haikalat.host.mixin.client;

import com.haikalat.host.client.Blaze3dRenderStage;
import com.haikalat.host.client.RenderStage;
import com.haikalat.host.client.RenderView;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.systems.RenderSystem;
import net.neoforged.bus.api.Event;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.client.gui.GuiLayerManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Slice;

@Mixin(value = GuiLayerManager.class, remap = false)
abstract class GuiLayerManagerMixin {
    @WrapOperation(method = "render", slice = @Slice(from = @At(value = "NEW", target = "net/neoforged/neoforge/client/event/RenderGuiEvent$Post")),
            at = @At(value = "INVOKE", target = "Lnet/neoforged/bus/api/IEventBus;post(Lnet/neoforged/bus/api/Event;)Lnet/neoforged/bus/api/Event;"))
    private Event haikalathost$hudStage(IEventBus bus, Event event, Operation<Event> original) {
        if (!RenderStage.isAvailable() || !RenderStage.HUD.hasListeners()) return original.call(bus, event);
        var graphics = ((RenderGuiEvent.Post) event).getGuiGraphics();
        var view = new RenderView(RenderSystem.getProjectionMatrix(), RenderSystem.getModelViewMatrix());
        return Blaze3dRenderStage.handoff(RenderStage.HUD, view, graphics.bufferSource(), graphics::flush,
                () -> original.call(bus, event));
    }
}
