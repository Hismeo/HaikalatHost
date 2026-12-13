package com.haikalat.check.performance.mixin;

import net.minecraft.client.renderer.LightTexture;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Hold the random torch flicker constant between framebuffer captures. */
@Mixin(LightTexture.class)
abstract class LightTextureMixin {
    @Shadow private float blockLightRedFlicker;

    @Inject(method = "tick", at = @At("RETURN"))
    private void hostperf$steadyBlockLight(CallbackInfo callback) {
        blockLightRedFlicker = 0.0F;
    }
}
