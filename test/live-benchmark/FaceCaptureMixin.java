package com.haikalat.check.performance.mixin;

import com.haikalat.check.performance.LiveProbe;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(VertexBuffer.class)
abstract class FaceCaptureMixin {
    @Inject(method = "upload", at = @At("HEAD"))
    private void hostperf$faces(MeshData mesh, CallbackInfo ci) {
        LiveProbe.captureFaces(mesh);
    }
}
