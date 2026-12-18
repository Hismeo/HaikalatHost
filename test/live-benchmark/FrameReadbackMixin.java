package com.haikalat.check.performance.mixin;

import com.haikalat.check.performance.FrameProbe;
import com.mojang.blaze3d.systems.RenderSystem;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(RenderSystem.class)
abstract class FrameReadbackMixin {
    @Inject(method = "flipFrame", at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/glfw/GLFW;glfwSwapBuffers(J)V", remap = false))
    private static void hostperf$beforeSwap(long window, CallbackInfo ci) { FrameProbe.readback(); }
}
