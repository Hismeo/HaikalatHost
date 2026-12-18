package com.haikalat.check.performance.mixin;

import net.minecraft.client.DeltaTracker;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

@Pseudo
@Mixin(targets = "com.haikalat.host.minecraft.lifecycle.WorldRuntime", remap = false)
abstract class FrameClockMixin {
    @ModifyVariable(method = "collect", at = @At("HEAD"), argsOnly = true, ordinal = 0)
    private DeltaTracker hostperf$worldClock(DeltaTracker delta) { return DeltaTracker.ZERO; }
}
