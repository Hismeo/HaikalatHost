package com.haikalat.host.mixin;

import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(BufferUploader.class)
public interface BufferUploaderInvoker {
    @Invoker("upload")
    static VertexBuffer haikalatHost$upload(MeshData mesh) {
        throw new AssertionError();
    }
}
