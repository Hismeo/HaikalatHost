package com.haikalat.check.performance.mixin;

import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Keep the mouse from moving the fixture camera; this mod is never shipped with Host. */
@Mixin(MouseHandler.class)
abstract class MouseMixin {
    @Inject(method = "grabMouse", at = @At("HEAD"), cancellable = true)
    private void hostperf$keepCursorFree(CallbackInfo callback) { callback.cancel(); }
}
