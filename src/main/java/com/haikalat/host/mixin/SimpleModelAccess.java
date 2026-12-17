package com.haikalat.host.mixin;

import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.resources.model.SimpleBakedModel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.List;

@Mixin(SimpleBakedModel.class)
public interface SimpleModelAccess {
    @Accessor("unculledFaces") List<BakedQuad> haikalatHost$unculled();
}
