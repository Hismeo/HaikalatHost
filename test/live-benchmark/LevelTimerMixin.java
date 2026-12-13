package com.haikalat.check.performance.mixin;

import com.haikalat.check.performance.LiveProbe;
import net.minecraft.client.renderer.LevelRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelRenderer.class)
abstract class LevelTimerMixin {
    @Inject(method = "renderLevel", at = @At("HEAD"))
    private void hostperf$beginLevel(CallbackInfo ci) { LiveProbe.levelStart(); }

    @Inject(method = "renderLevel", at = @At("RETURN"))
    private void hostperf$endLevel(CallbackInfo ci) { LiveProbe.levelEnd(); }
}
