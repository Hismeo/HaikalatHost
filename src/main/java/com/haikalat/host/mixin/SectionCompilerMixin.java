package com.haikalat.host.mixin;

import com.haikalat.host.frontend.scene.SectionCells;
import com.haikalat.host.integration.HostOptions;
import com.haikalat.host.integration.WorldRendererGuard;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import net.minecraft.client.renderer.block.BlockModelShaper;
import net.minecraft.client.renderer.block.BlockRenderDispatcher;
import net.minecraft.client.renderer.chunk.RenderChunkRegion;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.client.renderer.chunk.VisGraph;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.client.model.lighting.LightPipelineAwareModelBlockRenderer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(SectionCompiler.class)
abstract class SectionCompilerMixin {
    @Shadow @Final private BlockRenderDispatcher blockRenderer;
    @Unique private volatile boolean haikalatHost$reported;

    @WrapOperation(method = WorldRendererGuard.SECTION_METHOD, require = 0, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/core/BlockPos;betweenClosed(Lnet/minecraft/core/BlockPos;Lnet/minecraft/core/BlockPos;)Ljava/lang/Iterable;"))
    private Iterable<BlockPos> haikalatHost$cells(BlockPos start, BlockPos end, Operation<Iterable<BlockPos>> original,
            @Local(argsOnly = true) RenderChunkRegion region, @Local VisGraph graph,
            @Share("cells") LocalRef<SectionCells> cells) {
        if (WorldRendererGuard.stockCompiler() && ((Object) this).getClass() == SectionCompiler.class
                && region.getClass() == RenderChunkRegion.class && graph.getClass() == VisGraph.class
                && graph instanceof SectionCells.Occlusion occlusion && blockRenderer.getClass() == BlockRenderDispatcher.class
                && blockRenderer.getBlockModelShaper().getClass() == BlockModelShaper.class
                && blockRenderer.getModelRenderer().getClass() == LightPipelineAwareModelBlockRenderer.class) {
            var scan = SectionCells.read(start, region, blockRenderer, occlusion);
            cells.set(scan);
            return scan;
        }
        if (HostOptions.TERRAIN_STATS && !haikalatHost$reported) {
            haikalatHost$reported = true;
            com.mojang.logging.LogUtils.getLogger().info("Haikalat section scan fallback: stock={} compiler={} region={} graph={} bulk={} dispatcher={} shaper={} renderer={}",
                    WorldRendererGuard.stockCompiler(), getClass(), region.getClass(), graph.getClass(),
                    graph instanceof SectionCells.Occlusion, blockRenderer.getClass(),
                    blockRenderer.getBlockModelShaper().getClass(), blockRenderer.getModelRenderer().getClass());
        }
        return original.call(start, end);
    }

    @WrapOperation(method = WorldRendererGuard.SECTION_METHOD, require = 0, at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/chunk/RenderChunkRegion;getBlockState(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/level/block/state/BlockState;"))
    private BlockState haikalatHost$state(RenderChunkRegion region, BlockPos pos, Operation<BlockState> original,
            @Share("cells") LocalRef<SectionCells> cells) {
        var scan = cells.get();
        return scan == null ? original.call(region, pos) : scan.current();
    }
}
