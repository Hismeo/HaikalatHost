package com.haikalat.check.performance.mixin;

import com.haikalat.check.performance.FrameProbe;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;

/** The original body is still unchanged when ordinary postApply plugins inspect it. */
@Mixin(value = GameRenderer.class, priority = 1200)
abstract class FrameWrapperMixin {
    @WrapMethod(method = "render")
    private void hostperf$wrapFrame(DeltaTracker delta, boolean world, Operation<Void> next) {
        FrameProbe.foreignFrame();
        next.call(delta, world);
    }
}
