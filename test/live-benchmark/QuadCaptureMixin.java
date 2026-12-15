package com.haikalat.check.performance.mixin;

import com.haikalat.check.performance.LiveProbe;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexSorting;
import net.minecraft.client.renderer.MultiBufferSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Optional stock-only recorder. Observe the completed vanilla index buffer before its owner draws. */
@Mixin(MultiBufferSource.BufferSource.class)
abstract class QuadCaptureMixin {
    @Redirect(method = "endBatch(Lnet/minecraft/client/renderer/RenderType;Lcom/mojang/blaze3d/vertex/BufferBuilder;)V",
            at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/vertex/MeshData;sortQuads(Lcom/mojang/blaze3d/vertex/ByteBufferBuilder;Lcom/mojang/blaze3d/vertex/VertexSorting;)Lcom/mojang/blaze3d/vertex/MeshData$SortState;"))
    private MeshData.SortState hostperf$capture(MeshData mesh, ByteBufferBuilder output, VertexSorting sorting) {
        var result = mesh.sortQuads(output, sorting);
        if (result != null) LiveProbe.captureOrder(this, mesh, result, sorting);
        return result;
    }
}
