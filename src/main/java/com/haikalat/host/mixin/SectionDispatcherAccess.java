package com.haikalat.host.mixin;

import net.minecraft.client.renderer.SectionBufferBuilderPack;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(SectionRenderDispatcher.class)
public interface SectionDispatcherAccess {
    @Accessor("closed") boolean haikalatHost$closed();
    @Accessor("fixedBuffers") SectionBufferBuilderPack haikalatHost$fixedBuffers();
}
