package com.haikalat.host.mixin;

import com.haikalat.host.bridge.command.ImmediateQuadOrder;
import com.haikalat.host.integration.HostOptions;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexSorting;
import com.mojang.logging.LogUtils;
import net.minecraft.client.renderer.MultiBufferSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(MultiBufferSource.BufferSource.class)
abstract class ImmediateBatchMixin {
    @Unique private ImmediateQuadOrder haikalatHost$sort;
    @Unique private boolean haikalatHost$reportedSort;

    @WrapOperation(method = "endBatch(Lnet/minecraft/client/renderer/RenderType;Lcom/mojang/blaze3d/vertex/BufferBuilder;)V",
            at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/vertex/MeshData;sortQuads(Lcom/mojang/blaze3d/vertex/ByteBufferBuilder;Lcom/mojang/blaze3d/vertex/VertexSorting;)Lcom/mojang/blaze3d/vertex/MeshData$SortState;"))
    private MeshData.SortState haikalatHost$immediate(MeshData mesh, ByteBufferBuilder output, VertexSorting sorting,
                                                       Operation<MeshData.SortState> original) {
        if (RenderSystem.isOnRenderThread() && ((Object) this).getClass() == MultiBufferSource.BufferSource.class
                && mesh.getClass() == MeshData.class && output.getClass() == ByteBufferBuilder.class) {
            if (haikalatHost$sort == null) haikalatHost$sort = new ImmediateQuadOrder();
            if (haikalatHost$sort.begin(mesh.drawState(), sorting)) {
                try {
                    var result = original.call(mesh, output, haikalatHost$sort);
                    if (HostOptions.DIAGNOSTICS && !haikalatHost$reportedSort && result != null
                            && mesh.drawState().vertexCount() >= 1024) {
                        haikalatHost$reportedSort = true;
                        LogUtils.getLogger().info("Haikalat immediate order: {} quads, {} indices",
                                result.centroids().length, result.indexType());
                    }
                    return result;
                } finally {
                    haikalatHost$sort.end();
                }
            }
        }
        return original.call(mesh, output, sorting);
    }
}
