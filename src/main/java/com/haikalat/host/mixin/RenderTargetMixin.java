package com.haikalat.host.mixin;

import com.haikalat.host.resource.TargetGeneration;
import com.mojang.blaze3d.pipeline.RenderTarget;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(RenderTarget.class)
abstract class RenderTargetMixin implements TargetGeneration {
    @Unique private long haikalatHost$storageGeneration;

    @Override
    public long haikalatHost$storageGeneration() { return haikalatHost$storageGeneration; }

    @Inject(method = "destroyBuffers", at = @At("HEAD"))
    private void haikalatHost$invalidateStorage(CallbackInfo ci) { haikalatHost$storageGeneration++; }

    @Inject(method = "createBuffers", at = @At("HEAD"))
    private void haikalatHost$replaceStorage(int width, int height, boolean clearError, CallbackInfo ci) {
        haikalatHost$storageGeneration++;
    }
}
