package com.haikalat.host.mixin;

import com.haikalat.host.renderer.particle.BillboardCorners;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexFormatElement;
import org.joml.Quaternionf;
import org.lwjgl.system.MemoryUtil;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

import java.nio.ByteOrder;

/** Reserve exactly four stock particle vertices. The builder still owns the mesh and submits it. */
@Mixin(BufferBuilder.class)
abstract class ParticleBufferMixin implements BillboardCorners.Target {
    @Shadow @Final private ByteBufferBuilder buffer;
    @Shadow @Final private VertexFormat format;
    @Shadow @Final private VertexFormat.Mode mode;
    @Shadow @Final private int vertexSize;
    @Shadow private int elementsToFill;
    @Shadow private int vertices;
    @Shadow private long vertexPointer;
    @Shadow private boolean building;
    @Unique private BillboardCorners haikalatHost$corners;

    @Override public boolean haikalatHost$billboard(Quaternionf rotation, float x, float y, float z, float size,
                                                     float u0, float u1, float v0, float v1, int rgba, int light) {
        if (!building || elementsToFill != 0 || mode != VertexFormat.Mode.QUADS || vertexSize != 28
                || format != DefaultVertexFormat.PARTICLE || ByteOrder.nativeOrder() != ByteOrder.LITTLE_ENDIAN) return false;
        if (haikalatHost$corners == null) {
            if (format.getOffset(VertexFormatElement.POSITION) != 0 || format.getOffset(VertexFormatElement.UV0) != 12
                    || format.getOffset(VertexFormatElement.COLOR) != 20 || format.getOffset(VertexFormatElement.UV2) != 24) {
                return false;
            }
            haikalatHost$corners = new BillboardCorners();
        }
        var corners = haikalatHost$corners;
        corners.rotate(rotation);
        // A previous vertex, if present, is complete. QUADS has no line duplication.
        // Do not retain the address across a second reserve (which can move the storage).
        long start = buffer.reserve(4 * 28);
        for (int i = 0; i < 4; i++) {
            long at = start + i * 28L;
            var v = corners.vertex(i, size, x, y, z);
            MemoryUtil.memPutFloat(at, v.x);
            MemoryUtil.memPutFloat(at + 4, v.y);
            MemoryUtil.memPutFloat(at + 8, v.z);
            MemoryUtil.memPutFloat(at + 12, i < 2 ? u1 : u0);
            MemoryUtil.memPutFloat(at + 16, i == 0 || i == 3 ? v1 : v0);
            MemoryUtil.memPutInt(at + 20, rgba);
            MemoryUtil.memPutInt(at + 24, light);
        }
        vertices += 4;
        vertexPointer = start + 3 * 28;
        return true;
    }
}
