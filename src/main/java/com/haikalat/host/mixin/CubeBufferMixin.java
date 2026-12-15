package com.haikalat.host.mixin;

import com.haikalat.host.renderer.entity.CubeGeometry;
import com.haikalat.host.renderer.entity.CubeTarget;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexFormatElement;
import net.minecraft.util.FastColor;
import net.minecraft.util.Mth;
import org.joml.Vector3f;
import org.lwjgl.system.MemoryUtil;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

import java.nio.ByteOrder;

@Mixin(BufferBuilder.class)
abstract class CubeBufferMixin implements CubeTarget {
    @Shadow @Final private ByteBufferBuilder buffer;
    @Shadow @Final private VertexFormat format;
    @Shadow @Final private VertexFormat.Mode mode;
    @Shadow @Final private int vertexSize;
    @Shadow private int elementsToFill;
    @Shadow private int vertices;
    @Shadow private long vertexPointer;
    @Shadow private boolean building;
    @Unique private Vector3f[] haikalatHost$positions;
    @Unique private Vector3f haikalatHost$normal;
    @Unique private int[] haikalatHost$normals;

    @Override public boolean haikalatHost$writeCube(CubeGeometry mesh, PoseStack.Pose pose, int light, int overlay, int color) {
        if (!building || elementsToFill != 0 || mode != VertexFormat.Mode.QUADS || vertexSize != 36
                || format != DefaultVertexFormat.NEW_ENTITY || ByteOrder.nativeOrder() != ByteOrder.LITTLE_ENDIAN) return false;
        if (haikalatHost$positions == null) {
            if (format.getOffset(VertexFormatElement.POSITION) != 0 || format.getOffset(VertexFormatElement.COLOR) != 12
                    || format.getOffset(VertexFormatElement.UV0) != 16 || format.getOffset(VertexFormatElement.UV1) != 24
                    || format.getOffset(VertexFormatElement.UV2) != 28 || format.getOffset(VertexFormatElement.NORMAL) != 32)
                return false;
            haikalatHost$positions = CubeGeometry.scratch();
            haikalatHost$normal = new Vector3f();
            haikalatHost$normals = new int[6];
        }
        int count = mesh.vertexCount();
        mesh.transform(pose.pose(), haikalatHost$positions);
        for (int face = 0; face < count / 4; face++) {
            Vector3f n = pose.transformNormal(mesh.normal(face), haikalatHost$normal);
            haikalatHost$normals[face] = haikalatHost$component(n.x) | haikalatHost$component(n.y) << 8
                    | haikalatHost$component(n.z) << 16;
        }
        int rgba = FastColor.ABGR32.fromArgb32(color);
        // There are no callbacks or reserves between obtaining and consuming the native pointer.
        long start = buffer.reserve(count * 36);
        for (int i = 0; i < count; i++) {
            long at = start + i * 36L;
            Vector3f p = haikalatHost$positions[mesh.index(i)];
            MemoryUtil.memPutFloat(at, p.x);
            MemoryUtil.memPutFloat(at + 4, p.y);
            MemoryUtil.memPutFloat(at + 8, p.z);
            MemoryUtil.memPutInt(at + 12, rgba);
            MemoryUtil.memPutFloat(at + 16, mesh.u(i));
            MemoryUtil.memPutFloat(at + 20, mesh.v(i));
            MemoryUtil.memPutInt(at + 24, overlay);
            MemoryUtil.memPutInt(at + 28, light);
            int normal = haikalatHost$normals[i / 4];
            MemoryUtil.memPutShort(at + 32, (short) normal);
            MemoryUtil.memPutByte(at + 34, (byte) (normal >>> 16)); // byte 35 is padding
        }
        vertices += count;
        vertexPointer = start + (count - 1) * 36L;
        return true;
    }

    @Unique private static int haikalatHost$component(float value) {
        return (int) (Mth.clamp(value, -1f, 1f) * 127f) & 255;
    }
}
