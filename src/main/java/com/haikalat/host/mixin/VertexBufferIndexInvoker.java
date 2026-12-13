package com.haikalat.host.mixin;

import com.mojang.blaze3d.vertex.VertexBuffer;
import com.mojang.blaze3d.vertex.VertexFormat;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(VertexBuffer.class)
public interface VertexBufferIndexInvoker {
    @Invoker("getIndexType")
    VertexFormat.IndexType haikalatHost$indexType();
}
