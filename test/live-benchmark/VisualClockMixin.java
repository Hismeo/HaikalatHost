package com.haikalat.check.performance.mixin;

import net.minecraft.Util;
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
        int previous = renderer.getTicks();
        var access = (VisibleSectionsAccessor)renderer;
        var clock = Util.timeSource;
        Thread owner = Thread.currentThread();
        long fixed = Math.floorDiv(clock.getAsLong(), 3_000_000_000L) * 3_000_000_000L + 750_000_000L;
        boolean border = "border".equals(System.getProperty("hostperf.scene"));
        var level = net.minecraft.client.Minecraft.getInstance().level;
        String scene = System.getProperty("hostperf.scene");
        boolean objects = "objects".equals(scene) || "poses".equals(scene) || "actors".equals(scene) || "creatures".equals(scene)
                || "displays".equals(scene) || "figures".equals(scene);
        long time = level.getGameTime();
        try {
            access.hostperf$ticks(100);
            if (objects) level.setGameTime(100);
            if (border) Util.timeSource = () -> Thread.currentThread() == owner ? fixed : clock.getAsLong();
            renderer.renderLevel(DeltaTracker.ZERO, outline, camera, game, light, view, projection);
        } finally {
            if (objects) level.setGameTime(time);
            if (border) Util.timeSource = clock;
            access.hostperf$ticks(previous);
        }
    }
}
