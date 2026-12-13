package com.haikalat.host.mixin;

import com.haikalat.host.bridge.command.ImmediateQuadOrder;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexSorting;
import org.joml.Vector3f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.nio.ByteBuffer;

@Mixin(MeshData.class)
abstract class ImmediateMeshMixin {
    @WrapOperation(method = "sortQuads", at = @At(value = "INVOKE", target =
            "Lcom/mojang/blaze3d/vertex/MeshData;unpackQuadCentroids(Ljava/nio/ByteBuffer;ILcom/mojang/blaze3d/vertex/VertexFormat;)[Lorg/joml/Vector3f;"))
    private Vector3f[] haikalatHost$unpack(ByteBuffer vertices, int count, VertexFormat format,
                                           Operation<Vector3f[]> original, @Local(argsOnly = true) VertexSorting sorting) {
        if (sorting instanceof ImmediateQuadOrder borrowed) {
            var centers = borrowed.unpack(vertices, count, format.getVertexSize());
            if (centers != null) return centers;
        }
        return original.call(vertices, count, format);
    }
}
