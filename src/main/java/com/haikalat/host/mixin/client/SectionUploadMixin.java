package com.haikalat.host.mixin.client;

import com.haikalat.host.client.TerrainMultiDraw;
import com.haikalat.host.client.TerrainVertexBufferAccess;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexBuffer;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Only the render-thread runnables enqueued by the stock section dispatcher. */
@Mixin(SectionRenderDispatcher.class)
abstract class SectionUploadMixin {
    @WrapMethod(method = "lambda$uploadSectionLayer$5")
    private static void haikalathost$uploadSection(VertexBuffer buffer, MeshData mesh, Operation<Void> original) {
        var access = (TerrainVertexBufferAccess) buffer;
        int previous = access.haikalathost$enterSectionUpload(mesh);
        try {
            original.call(buffer, mesh);
        } finally {
            access.haikalathost$leaveSectionUpload(previous);
        }
    }

    @WrapMethod(method = "lambda$uploadSectionIndexBuffer$6")
    private static void haikalathost$resortSection(VertexBuffer buffer, ByteBufferBuilder.Result indices,
                                                      Operation<Void> original) {
        var access = (TerrainVertexBufferAccess) buffer;
        int previous = access.haikalathost$enterSectionUpload(null);
        try {
            original.call(buffer, indices);
        } finally {
            access.haikalathost$leaveSectionUpload(previous);
        }
    }

    @WrapOperation(method = {"lambda$uploadSectionLayer$5", "lambda$uploadSectionIndexBuffer$6"}, at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/vertex/VertexBuffer;bind()V"), require = 2)
    private static void haikalathost$bindForUpload(VertexBuffer buffer, Operation<Void> original) {
        if (((TerrainVertexBufferAccess) buffer).haikalathost$directSectionUpload()) {
            // Keep both BufferUploader invalidation and the original end-of-task unbind.
            // The actual upload, mesh close and task completion still run in vanilla.
            BufferUploader.invalidate();
            if (TerrainMultiDraw.profileUploads()) TerrainMultiDraw.reportDirectSectionUpload();
        } else {
            original.call(buffer);
        }
    }
}
