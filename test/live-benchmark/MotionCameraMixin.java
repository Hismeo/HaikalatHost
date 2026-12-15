package com.haikalat.check.performance.mixin;

import com.haikalat.check.performance.LiveProbe;
import net.minecraft.client.Camera;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Move the camera, leaving the player and vanilla visibility and upload algorithms untouched. */
@Mixin(Camera.class)
abstract class MotionCameraMixin {
    @Shadow public abstract Vec3 getPosition();
    @Shadow protected abstract void setPosition(double x, double y, double z);

    @Inject(method = "setup", at = @At("RETURN"))
    private void hostperf$shift(CallbackInfo ci) {
        double dx = LiveProbe.cameraOffset();
        if (dx != 0) {
            Vec3 eye = getPosition();
            setPosition(eye.x + dx, eye.y, eye.z);
        }
    }
}
