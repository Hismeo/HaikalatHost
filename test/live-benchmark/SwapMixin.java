package com.haikalat.check.performance.mixin;

import com.haikalat.check.performance.LiveProbe;
import com.mojang.blaze3d.platform.Window;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Window.class)
abstract class SwapMixin {
    @Inject(method = "updateDisplay", at = @At("HEAD"))
    private void hostperf$beforeSwap(CallbackInfo callback) {
        LiveProbe.terrainPreparation(LiveProbe.Preparation.DISPLAY, true);
    }

    @Inject(method = "updateDisplay", at = @At("TAIL"))
    private void hostperf$afterSwap(CallbackInfo callback) {
        LiveProbe.terrainPreparation(LiveProbe.Preparation.DISPLAY, false);
        LiveProbe.swapped((Window) (Object) this);
    }
}
