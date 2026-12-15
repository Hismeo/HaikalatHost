package com.haikalat.check.performance.mixin;

import com.haikalat.check.performance.LiveProbe;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.MeshData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import static com.haikalat.check.performance.LiveProbe.Preparation.QUAD_SORT;

@Mixin(MeshData.class)
abstract class SortTimerMixin {
    @Inject(method = "sortQuads", at = @At("HEAD"))
    private void hostperf$sortStart(CallbackInfoReturnable<MeshData.SortState> ci) {
        if (RenderSystem.isOnRenderThread()) LiveProbe.terrainPreparation(QUAD_SORT, true);
    }

    @Inject(method = "sortQuads", at = @At("RETURN"))
    private void hostperf$sortEnd(CallbackInfoReturnable<MeshData.SortState> ci) {
        if (RenderSystem.isOnRenderThread()) LiveProbe.terrainPreparation(QUAD_SORT, false);
    }
}
