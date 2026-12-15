package com.haikalat.host.mixin;

import com.haikalat.host.frontend.blaze3d.TerrainBufferAccess;
import com.haikalat.host.integration.HostOptions;
import com.haikalat.host.renderer.terrain.TerrainGeometry;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(VertexBuffer.class)
abstract class VertexBufferMixin implements TerrainBufferAccess {
    @Shadow private int vertexBufferId;
    @Shadow private int indexBufferId;
    @Shadow private RenderSystem.AutoStorageIndexBuffer sequentialIndices;
    @Unique private boolean haikalatHost$tracked, haikalatHost$sorted;
    @Unique private TerrainGeometry haikalatHost$geometry;

    @Override public TerrainGeometry haikalatHost$geometry() { return haikalatHost$geometry; }

    @Override
    public void haikalatHost$trackTerrainGeometry(boolean sorted) {
        haikalatHost$tracked = true;
        haikalatHost$sorted = sorted;
    }

    @Inject(method = "upload", at = @At("HEAD"))
    private void haikalatHost$uploadStart(MeshData mesh, CallbackInfo ci) {
        if (!haikalatHost$tracked || vertexBufferId <= 0) return;
        // ViewArea creates buffers for every height and layer, most of which never receive a mesh.
        if (haikalatHost$geometry == null) {
            haikalatHost$geometry = new TerrainGeometry(HostOptions.TERRAIN.cull() && !haikalatHost$sorted,
                    haikalatHost$sorted, HostOptions.TERRAIN_FACES);
        }
        haikalatHost$geometry.beginUpload(mesh);
    }

    @Inject(method = "upload", at = @At("RETURN"))
    private void haikalatHost$uploadEnd(CallbackInfo ci) {
        if (haikalatHost$geometry != null) {
            haikalatHost$geometry.finishUpload(vertexBufferId, sequentialIndices == null ? indexBufferId : 0);
        }
    }

    @Inject(method = "uploadIndexBuffer(Lcom/mojang/blaze3d/vertex/ByteBufferBuilder$Result;)V", at = @At("HEAD"))
    private void haikalatHost$beginResort(ByteBufferBuilder.Result result, CallbackInfo ci) {
        if (haikalatHost$geometry != null && vertexBufferId > 0) haikalatHost$geometry.beginResort(result.byteBuffer());
    }

    @Inject(method = "uploadIndexBuffer(Lcom/mojang/blaze3d/vertex/ByteBufferBuilder$Result;)V", at = @At("RETURN"))
    private void haikalatHost$endResort(CallbackInfo ci) {
        if (haikalatHost$geometry != null) haikalatHost$geometry.finishResort(indexBufferId);
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void haikalatHost$invalidateGeometry(CallbackInfo ci) {
        if (haikalatHost$geometry != null) haikalatHost$geometry.invalidate();
    }
}
