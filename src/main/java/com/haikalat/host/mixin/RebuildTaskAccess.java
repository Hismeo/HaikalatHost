package com.haikalat.host.mixin;

import net.minecraft.client.renderer.SectionBufferBuilderPack;
import net.minecraft.client.renderer.chunk.RenderChunkRegion;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

import java.util.concurrent.CompletableFuture;

/** Only a newly created task is inspected, before it is ever published to a worker. */
@Mixin(targets = "net.minecraft.client.renderer.chunk.SectionRenderDispatcher$RenderSection$RebuildTask")
public interface RebuildTaskAccess {
    @Accessor("region") RenderChunkRegion haikalatHost$region();
    @Invoker("doTask") CompletableFuture<?> haikalatHost$run(SectionBufferBuilderPack buffers);
}
