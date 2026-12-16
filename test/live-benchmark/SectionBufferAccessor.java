package com.haikalat.check.performance.mixin;

import com.mojang.blaze3d.vertex.VertexBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(VertexBuffer.class)
public interface SectionBufferAccessor {
    @Accessor("indexCount")
    int hostperf$indexCount();

    @Accessor("vertexBufferId")
    int hostperf$privateBuffer();

    @Accessor("arrayObjectId")
    int hostperf$vao();
}
