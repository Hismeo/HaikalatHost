package com.haikalat.check.performance.mixin;

import com.haikalat.check.performance.FrameProbe;
import com.haikalat.check.performance.LiveProbe;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Observe Host's actual presenter without injecting into either audited native method. */
@Pseudo
@Mixin(targets = "com.haikalat.host.minecraft.frame.ClientWindow", remap = false)
abstract class WindowTimerMixin {
    @Inject(method = "canSplit", at = @At("RETURN"))
    private void hostperf$flip(CallbackInfoReturnable<Boolean> ci) {
        if (!ci.getReturnValue()) throw new IllegalStateException("Expected separate Host presentation");
        LiveProbe.flipStart();
    }

    @Inject(method = "drainGraphics", at = @At("HEAD"))
    private void hostperf$queue(CallbackInfo ci) { LiveProbe.queueStart(); }

    @Inject(method = "swap", at = @At("HEAD"))
    private void hostperf$before(CallbackInfo ci) {
        FrameProbe.readback();
        LiveProbe.swapStart();
    }

    @Inject(method = "swap", at = @At("RETURN"))
    private void hostperf$after(CallbackInfo ci) { LiveProbe.swapEnd(); }

    @Inject(method = "applyMode", at = @At("RETURN"))
    private void hostperf$complete(CallbackInfo ci) { LiveProbe.swapped(Minecraft.getInstance().getWindow()); }
}
