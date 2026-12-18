package com.haikalat.check.performance.mixin;

import com.haikalat.check.performance.VisualClock;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Selected visual fixtures only. Animate clouds, precipitation and border texture at the same phase
 * on both sides. Restore the real clock and tick counter before returning to the game. */
@Mixin(GameRenderer.class)
abstract class VisualClockMixin {
    @Redirect(method = "renderLevel", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/LevelRenderer;renderLevel("
                    + "Lnet/minecraft/client/DeltaTracker;ZLnet/minecraft/client/Camera;"
                    + "Lnet/minecraft/client/renderer/GameRenderer;Lnet/minecraft/client/renderer/LightTexture;"
                    + "Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;)V"))
    private void hostperf$fixedPhase(LevelRenderer renderer, DeltaTracker ignored, boolean outline,
                                    Camera camera, GameRenderer game, LightTexture light,
                                    Matrix4f view, Matrix4f projection) {
        try (var clock=new VisualClock(renderer)) {
            renderer.renderLevel(DeltaTracker.ZERO, outline, camera, game, light, view, projection);
        }
    }
}
