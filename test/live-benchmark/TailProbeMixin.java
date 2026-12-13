package com.haikalat.check.performance.mixin;

import com.haikalat.check.performance.LiveProbe;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.MeshData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(BufferUploader.class)
abstract class TailProbeMixin {
    @Inject(method = "drawWithShader", at = @At("HEAD"))
    private static void hostperf$tail(MeshData mesh, CallbackInfo callback) {
        LiveProbe.sharedDraw(mesh);
    }
}
