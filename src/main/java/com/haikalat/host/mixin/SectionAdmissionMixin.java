package com.haikalat.host.mixin;

import com.haikalat.host.integration.ClientRenderRuntime;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.ModifyReceiver;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

import java.util.List;

/** Never intercept vanilla's worker queue or split a multi-layer upload. */
@Mixin(LevelRenderer.class)
abstract class SectionAdmissionMixin implements ClientRenderRuntime.Access {
    @Shadow private SectionRenderDispatcher sectionRenderDispatcher;

    // Only the async schedule loop uses java.util.List.iterator. The preceding
    // visible-section traversal uses fastutil's ObjectArrayList.iterator.
    @ModifyReceiver(method = "compileSections", at = @At(value = "INVOKE",
            target = "Ljava/util/List;iterator()Ljava/util/Iterator;"))
    private List<RenderSection> haikalatHost$selectSections(List<RenderSection> async) {
        haikalatHost$runtime().selectSections(sectionRenderDispatcher, async);
        return async;
    }

    @ModifyExpressionValue(method = "hasRenderedAllSections", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher;isQueueEmpty()Z"))
    private boolean haikalatHost$sectionsReady(boolean ready) {
        return ready && haikalatHost$runtime().sectionsReady();
    }
}
