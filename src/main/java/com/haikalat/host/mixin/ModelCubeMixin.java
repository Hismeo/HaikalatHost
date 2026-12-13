package com.haikalat.host.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.model.geom.ModelPart;
import org.joml.Vector3f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(ModelPart.Cube.class)
abstract class ModelCubeMixin {
    @Unique private Vector3f haikalatHost$point;

    // Both normal and position transforms overwrite the entire destination. Only
    // primitive components leave compile(), never a reference to this scratch.
    @WrapOperation(method = "compile", at = @At(value = "NEW", target = "()Lorg/joml/Vector3f;"))
    private Vector3f haikalatHost$point(Operation<Vector3f> original, @Local(argsOnly = true) VertexConsumer consumer) {
        if (((Object) this).getClass() != ModelPart.Cube.class || consumer.getClass() != BufferBuilder.class
                || !RenderSystem.isOnRenderThread()) return original.call();
        if (haikalatHost$point == null) haikalatHost$point = original.call();
        return haikalatHost$point;
    }
}
