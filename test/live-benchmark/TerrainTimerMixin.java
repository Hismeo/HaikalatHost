package com.haikalat.check.performance.mixin;

import com.haikalat.check.performance.LiveProbe;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.RenderType;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import static com.haikalat.check.performance.LiveProbe.Preparation.*;

@Mixin(LevelRenderer.class)
abstract class TerrainTimerMixin {
    @Inject(method = "setupRender", at = @At("HEAD"))
    private void hostperf$setupStart(CallbackInfo ci) { LiveProbe.terrainPreparation(SETUP_RENDER, true); }

    @Inject(method = "setupRender", at = @At("RETURN"))
    private void hostperf$setupEnd(CallbackInfo ci) { LiveProbe.terrainPreparation(SETUP_RENDER, false); }

    @Inject(method = "applyFrustum", at = @At("HEAD"))
    private void hostperf$frustumStart(CallbackInfo ci) { LiveProbe.terrainPreparation(APPLY_FRUSTUM, true); }

    @Inject(method = "applyFrustum", at = @At("RETURN"))
    private void hostperf$frustumEnd(CallbackInfo ci) { LiveProbe.terrainPreparation(APPLY_FRUSTUM, false); }

    @Inject(method = "compileSections", at = @At("HEAD"))
    private void hostperf$compileStart(CallbackInfo ci) { LiveProbe.terrainPreparation(COMPILE_SECTIONS, true); }

    @Inject(method = "compileSections", at = @At("RETURN"))
    private void hostperf$compileEnd(CallbackInfo ci) { LiveProbe.terrainPreparation(COMPILE_SECTIONS, false); }

    @Inject(method = "compileSections", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher;uploadAllPendingUploads()V"))
    private void hostperf$uploadStart(CallbackInfo ci) { LiveProbe.terrainPreparation(SECTION_UPLOADS, true); }

    @Inject(method = "compileSections", at = @At(value = "INVOKE", shift = At.Shift.AFTER, target =
            "Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher;uploadAllPendingUploads()V"))
    private void hostperf$uploadEnd(CallbackInfo ci) { LiveProbe.terrainPreparation(SECTION_UPLOADS, false); }

    @Inject(method = "renderSectionLayer", at = @At("HEAD"))
    private void hostperf$beginLayer(RenderType layer, double x, double y, double z,
                                     Matrix4f view, Matrix4f projection, CallbackInfo ci) {
        LiveProbe.terrainStart(layer);
    }

    @Inject(method = "renderSectionLayer", at = @At("RETURN"))
    private void hostperf$endLayer(RenderType layer, double x, double y, double z,
                                   Matrix4f view, Matrix4f projection, CallbackInfo ci) {
        LiveProbe.terrainEnd(layer);
    }
}
