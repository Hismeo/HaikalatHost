package com.haikalat.check.performance.mixin;

import com.haikalat.check.performance.VisibilityCapture;
import net.minecraft.client.renderer.chunk.VisGraph;
import net.minecraft.client.renderer.chunk.VisibilitySet;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.BitSet;

@Mixin(VisGraph.class)
abstract class VisibilityCaptureMixin {
    @Shadow @Final private BitSet bitSet;
    @Shadow private int empty;

    @Unique private long[] hostperf$opaque;

    @Inject(method = "resolve", at = @At("HEAD"))
    private void hostperf$before(CallbackInfoReturnable<VisibilitySet> ci) {
        if (empty != 0 && 4096 - empty >= 256 && !VisibilityCapture.full()) hostperf$opaque = bitSet.toLongArray();
    }

    @Inject(method = "resolve", at = @At("RETURN"))
    private void hostperf$after(CallbackInfoReturnable<VisibilitySet> ci) {
        if (hostperf$opaque != null) {
            VisibilityCapture.record(empty, hostperf$opaque, bitSet, ci.getReturnValue());
            hostperf$opaque = null;
        }
    }
}
