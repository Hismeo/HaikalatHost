package com.haikalat.host.mixin;

import com.haikalat.host.renderer.entity.ItemQuadInputs;
import com.mojang.blaze3d.vertex.BufferBuilder;
import org.joml.Vector3f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(BufferBuilder.class)
abstract class ItemBufferMixin implements ItemQuadInputs.Target {
    @Unique private ItemQuadInputs haikalatHost$item;

    @Override public void haikalatHost$offerItem(ItemQuadInputs inputs) {
        haikalatHost$item = inputs;
    }

    @Override public Vector3f haikalatHost$takeNormal(float[] brightness, int[] light) {
        if (haikalatHost$item == null) return null;
        var normal = haikalatHost$item.normalFor(brightness, light);
        if (normal != null) haikalatHost$item = null;
        return normal;
    }
}
