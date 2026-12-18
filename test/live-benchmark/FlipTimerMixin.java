package com.haikalat.check.performance.mixin;

import com.haikalat.check.performance.LiveProbe;
import com.mojang.blaze3d.systems.RenderSystem;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Clock the native call separately from both event polls. Never replace the swap. */
@Mixin(RenderSystem.class)
abstract class FlipTimerMixin {
    private static final String SWAP = "Lorg/lwjgl/glfw/GLFW;glfwSwapBuffers(J)V";

    @Inject(method = "flipFrame", at = @At("HEAD"))
    private static void hostperf$flip(long window, CallbackInfo ci) {
        LiveProbe.flipStart();
    }

    @Inject(method = "flipFrame", at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/systems/RenderSystem;replayQueue()V"))
    private static void hostperf$queue(long window, CallbackInfo ci) {
        LiveProbe.queueStart();
    }

    @Inject(method = "flipFrame", at = @At(value = "INVOKE", target = SWAP, remap = false))
    private static void hostperf$before(long window, CallbackInfo ci) {
        LiveProbe.swapStart();
    }

    @Inject(method = "flipFrame", at = @At(value = "INVOKE", target = SWAP, remap = false, shift = At.Shift.AFTER))
    private static void hostperf$after(long window, CallbackInfo ci) {
        LiveProbe.swapEnd();
    }
}
