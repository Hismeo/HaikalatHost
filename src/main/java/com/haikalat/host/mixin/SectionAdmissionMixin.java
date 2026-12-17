package com.haikalat.host.mixin;

import com.haikalat.host.integration.ClientRenderRuntime;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.client.renderer.LevelRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** A deferred section remains dirty until its actual dispatch, in either rendering mode. */
@Mixin(LevelRenderer.class)
abstract class SectionAdmissionMixin implements ClientRenderRuntime.Access {
    @ModifyExpressionValue(method = "hasRenderedAllSections", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher;isQueueEmpty()Z"))
    private boolean haikalatHost$sectionsReady(boolean ready) {
        return ready && haikalatHost$runtime().sectionsReady();
    }
}
