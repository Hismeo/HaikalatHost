package com.haikalat.check.performance.mixin;

import com.haikalat.check.performance.SectionTimings;
import net.minecraft.client.renderer.chunk.RenderChunkRegion;
import net.minecraft.client.renderer.chunk.RenderRegionCache;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Only the implementations are timed. Both classes also have forwarding overloads. */
@Mixin(RenderRegionCache.class)
abstract class RegionTimerMixin {
    @Unique private static final String hostperf$region = "createRegion(Lnet/minecraft/world/level/Level;"
            + "Lnet/minecraft/core/SectionPos;Z)Lnet/minecraft/client/renderer/chunk/RenderChunkRegion;";

    @Inject(method = hostperf$region, at = @At("HEAD"))
    private void hostperf$start(CallbackInfoReturnable<RenderChunkRegion> ci) { SectionTimings.beginRegion(); }

    @Inject(method = hostperf$region, at = @At("RETURN"))
    private void hostperf$end(CallbackInfoReturnable<RenderChunkRegion> ci) {
        SectionTimings.endRegion(ci.getReturnValue() == null);
    }
}

@Mixin(SectionCompiler.class)
abstract class SectionTimerMixin {
    @Unique private static final String hostperf$compile = "compile(Lnet/minecraft/core/SectionPos;"
            + "Lnet/minecraft/client/renderer/chunk/RenderChunkRegion;Lcom/mojang/blaze3d/vertex/VertexSorting;"
            + "Lnet/minecraft/client/renderer/SectionBufferBuilderPack;Ljava/util/List;)"
            + "Lnet/minecraft/client/renderer/chunk/SectionCompiler$Results;";

    @Inject(method = hostperf$compile, at = @At("HEAD"))
    private void hostperf$start(CallbackInfoReturnable<SectionCompiler.Results> ci) { SectionTimings.beginBuild(); }

    @Inject(method = hostperf$compile, at = @At(value = "INVOKE",
            target = "Lnet/neoforged/neoforge/client/ClientHooks;addAdditionalGeometry(Ljava/util/List;"
                    + "Ljava/util/function/Function;Lnet/minecraft/client/renderer/chunk/RenderChunkRegion;"
                    + "Lcom/mojang/blaze3d/vertex/PoseStack;)V"))
    private void hostperf$blocks(CallbackInfoReturnable<SectionCompiler.Results> ci) { SectionTimings.afterBlocks(); }

    @Inject(method = hostperf$compile, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/chunk/VisGraph;resolve()Lnet/minecraft/client/renderer/chunk/VisibilitySet;"))
    private void hostperf$geometry(CallbackInfoReturnable<SectionCompiler.Results> ci) { SectionTimings.beforeResolve(); }

    @Inject(method = hostperf$compile, at = @At("RETURN"))
    private void hostperf$end(CallbackInfoReturnable<SectionCompiler.Results> ci) {
        SectionTimings.endBuild(ci.getReturnValue());
    }
}
