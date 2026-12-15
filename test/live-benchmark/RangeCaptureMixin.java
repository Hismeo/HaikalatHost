package com.haikalat.check.performance.mixin;

import com.haikalat.check.performance.RangeCapture;
import com.kaleblangley.haikalat.gpu.memory.BufferArena;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Diagnostic Host-only run. Record physical returns, not the earlier logical eviction. */
@Mixin(value = BufferArena.class, remap = false)
abstract class RangeCaptureMixin {
    @Inject(method = "tryAllocate", at = @At("RETURN"))
    private void hostperf$allocate(int length, CallbackInfoReturnable<BufferArena.Allocation> cir) {
        var allocation = cir.getReturnValue();
        RangeCapture.event(this, ((BufferArena) (Object) this).capacity(), allocation == null ? -1 : allocation.offset(), length);
    }

    @Inject(method = "returnRange", at = @At("HEAD"))
    private void hostperf$release(int offset, int length, CallbackInfo ci) {
        RangeCapture.event(this, ((BufferArena) (Object) this).capacity(), offset, -length);
    }
}
