package com.haikalat.check.performance.mixin;

import com.haikalat.check.performance.FrameProbe;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = GameRenderer.class, priority = 1200)
abstract class FrameConflictMixin {
    @Inject(method = "render", at = @At("HEAD"))
    private void hostperf$foreignFrame(CallbackInfo ci) { FrameProbe.foreignFrame(); }
}
