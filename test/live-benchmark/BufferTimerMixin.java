package com.haikalat.check.performance.mixin;

import com.haikalat.check.performance.LiveProbe;
import com.mojang.blaze3d.vertex.VertexBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import static com.haikalat.check.performance.LiveProbe.Preparation.*;

@Mixin(VertexBuffer.class)
abstract class BufferTimerMixin {
    @Inject(method = "bind", at = @At("HEAD"))
    private void hostperf$bindStart(CallbackInfo ci) { LiveProbe.terrainPreparation(VBO_BIND, true); }

    @Inject(method = "bind", at = @At("RETURN"))
    private void hostperf$bindEnd(CallbackInfo ci) { LiveProbe.terrainPreparation(VBO_BIND, false); }

    @Inject(method = "upload", at = @At("HEAD"))
    private void hostperf$uploadStart(CallbackInfo ci) { LiveProbe.terrainPreparation(VBO_UPLOAD, true); }

    @Inject(method = "upload", at = @At("RETURN"))
    private void hostperf$uploadEnd(CallbackInfo ci) { LiveProbe.terrainPreparation(VBO_UPLOAD, false); }
}
