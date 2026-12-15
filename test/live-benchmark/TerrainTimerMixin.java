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
    // These CPU windows overlap: e.g. the first sky bind is part of both SKY and VBO_BIND.
    @Inject(method = "renderSky", at = @At("HEAD"))
    private void hostperf$skyStart(CallbackInfo ci) { LiveProbe.terrainPreparation(SKY, true); }

    @Inject(method = "renderSky", at = @At("RETURN"))
    private void hostperf$skyEnd(CallbackInfo ci) { LiveProbe.terrainPreparation(SKY, false); }

    @Inject(method = "renderSky", at = @At(value = "INVOKE", ordinal = 0,
            target = "Lcom/mojang/blaze3d/vertex/VertexBuffer;bind()V"))
    private void hostperf$skyBindStart(CallbackInfo ci) { LiveProbe.terrainPreparation(SKY_FIRST_BIND, true); }

    @Inject(method = "renderSky", at = @At(value = "INVOKE", ordinal = 0, shift = At.Shift.AFTER,
            target = "Lcom/mojang/blaze3d/vertex/VertexBuffer;bind()V"))
    private void hostperf$skyBindEnd(CallbackInfo ci) { LiveProbe.terrainPreparation(SKY_FIRST_BIND, false); }

    // A renderer may cancel renderClouds at HEAD. Time the actual invocation in
    // renderLevel, including the replacement, without relying on a stock RETURN.
    @Inject(method = "renderLevel", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/LevelRenderer;renderClouds(Lcom/mojang/blaze3d/vertex/PoseStack;Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;FDDD)V"))
    private void hostperf$cloudsStart(CallbackInfo ci) { LiveProbe.terrainPreparation(CLOUDS, true); }

    @Inject(method = "renderLevel", at = @At(value = "INVOKE", shift = At.Shift.AFTER, target =
            "Lnet/minecraft/client/renderer/LevelRenderer;renderClouds(Lcom/mojang/blaze3d/vertex/PoseStack;Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;FDDD)V"))
    private void hostperf$cloudsEnd(CallbackInfo ci) { LiveProbe.terrainPreparation(CLOUDS, false); }

    @Inject(method = "renderEntity", at = @At("HEAD"))
    private void hostperf$entityStart(CallbackInfo ci) { LiveProbe.terrainPreparation(ENTITY_DRAWS, true); }

    @Inject(method = "renderEntity", at = @At("RETURN"))
    private void hostperf$entityEnd(CallbackInfo ci) { LiveProbe.terrainPreparation(ENTITY_DRAWS, false); }

    // Sum the stock calls in either graphics mode. Exclude the separate AFTER_PARTICLES callback.
    @Inject(method = "renderLevel", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/particle/ParticleEngine;render(Lnet/minecraft/client/renderer/LightTexture;Lnet/minecraft/client/Camera;FLnet/minecraft/client/renderer/culling/Frustum;Ljava/util/function/Predicate;)V"))
    private void hostperf$particleStart(CallbackInfo ci) { LiveProbe.terrainPreparation(PARTICLES, true); }

    @Inject(method = "renderLevel", at = @At(value = "INVOKE", shift = At.Shift.AFTER, target =
            "Lnet/minecraft/client/particle/ParticleEngine;render(Lnet/minecraft/client/renderer/LightTexture;Lnet/minecraft/client/Camera;FLnet/minecraft/client/renderer/culling/Frustum;Ljava/util/function/Predicate;)V"))
    private void hostperf$particleEnd(CallbackInfo ci) { LiveProbe.terrainPreparation(PARTICLES, false); }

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
