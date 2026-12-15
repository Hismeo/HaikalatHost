package com.haikalat.check.performance.mixin;

import com.haikalat.check.performance.LiveProbe;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import static com.haikalat.check.performance.LiveProbe.Preparation.*;

@Mixin(GameRenderer.class)
abstract class GuiTimerMixin {
    @Inject(method = "render", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/gui/Gui;render(Lnet/minecraft/client/gui/GuiGraphics;Lnet/minecraft/client/DeltaTracker;)V"))
    private void hostperf$hudStart(CallbackInfo ci) { LiveProbe.terrainPreparation(HUD, true); }

    @Inject(method = "render", at = @At(value = "INVOKE", shift = At.Shift.AFTER, target =
            "Lnet/minecraft/client/gui/Gui;render(Lnet/minecraft/client/gui/GuiGraphics;Lnet/minecraft/client/DeltaTracker;)V"))
    private void hostperf$hudEnd(CallbackInfo ci) { LiveProbe.terrainPreparation(HUD, false); }

    @Inject(method = "render", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/GuiGraphics;flush()V"))
    private void hostperf$flushStart(CallbackInfo ci) { LiveProbe.terrainPreparation(GUI_FLUSH, true); }

    @Inject(method = "render", at = @At(value = "INVOKE", shift = At.Shift.AFTER,
            target = "Lnet/minecraft/client/gui/GuiGraphics;flush()V"))
    private void hostperf$flushEnd(CallbackInfo ci) { LiveProbe.terrainPreparation(GUI_FLUSH, false); }
}
