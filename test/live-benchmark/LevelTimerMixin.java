package com.haikalat.check.performance.mixin;

import com.haikalat.check.performance.LiveProbe;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Measure the caller's entire world interval even when another renderer takes over the callee. */
@Mixin(GameRenderer.class)
abstract class LevelTimerMixin {
    private static final String WORLD = "Lnet/minecraft/client/renderer/LevelRenderer;renderLevel("
            + "Lnet/minecraft/client/DeltaTracker;ZLnet/minecraft/client/Camera;"
            + "Lnet/minecraft/client/renderer/GameRenderer;Lnet/minecraft/client/renderer/LightTexture;"
            + "Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;)V";

    @Inject(method = "renderLevel", at = @At(value = "INVOKE", target = WORLD))
    private void hostperf$beginLevel(CallbackInfo ci) { LiveProbe.levelStart(); }

    @Inject(method = "renderLevel", at = @At(value = "INVOKE", target = WORLD, shift = At.Shift.AFTER))
    private void hostperf$endLevel(CallbackInfo ci) { LiveProbe.levelEnd(); }
}
