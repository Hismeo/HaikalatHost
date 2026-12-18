package com.haikalat.check.performance.mixin;

import net.minecraft.client.renderer.LevelRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** A different mod has injected a real world hook. Skipping its method would lose that hook. */
@Mixin(value = LevelRenderer.class, priority = 1200)
abstract class OwnershipMixin {
    @Unique private boolean hostperf$seen;

    @Inject(method = "renderLevel", at = @At("HEAD"))
    private void hostperf$otherRenderer(CallbackInfo callback) {
        if (!hostperf$seen) {
            hostperf$seen = true;
            System.out.println("HOSTPERF OTHER_RENDERER entered");
        }
    }
}
