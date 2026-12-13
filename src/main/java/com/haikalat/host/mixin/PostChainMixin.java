package com.haikalat.host.mixin;

import com.haikalat.host.frontend.blaze3d.PostPassAccess;
import com.haikalat.host.integration.HostOptions;
import com.haikalat.host.pipeline.post.KnownPostPrograms;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.pipeline.RenderTarget;
import net.minecraft.client.renderer.PostChain;
import net.minecraft.client.renderer.PostPass;
import net.minecraft.server.packs.resources.ResourceProvider;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.function.IntSupplier;

@Mixin(PostChain.class)
abstract class PostChainMixin {
    @Shadow @Final private ResourceProvider resourceProvider;

    @Inject(method = "addPass", at = @At("RETURN"))
    private void haikalatHost$identify(String name, RenderTarget input, RenderTarget output, boolean linear,
                                       CallbackInfoReturnable<PostPass> callback) {
        if (!HostOptions.POST_GRAPH || HostOptions.incompatibleTerrainRenderer()) return;
        PostPass pass = callback.getReturnValue();
        ((PostPassAccess) pass).haikalatHost$identify(KnownPostPrograms.auxiliarySamplers(resourceProvider, pass.getEffect()));
    }

    @WrapOperation(method = "parsePassNode", at = @At(value = "INVOKE", ordinal = 1, target =
            "Lnet/minecraft/client/renderer/PostPass;addAuxAsset(Ljava/lang/String;Ljava/util/function/IntSupplier;II)V"))
    private void haikalatHost$auxDepth(PostPass pass, String sampler, IntSupplier supplier, int width, int height,
                                       Operation<Void> original, @Local(ordinal = 2) RenderTarget target) {
        original.call(pass, sampler, supplier, width, height);
        ((PostPassAccess) pass).haikalatHost$bindAuxiliary(sampler, supplier, target, true);
    }

    @WrapOperation(method = "parsePassNode", at = @At(value = "INVOKE", ordinal = 2, target =
            "Lnet/minecraft/client/renderer/PostPass;addAuxAsset(Ljava/lang/String;Ljava/util/function/IntSupplier;II)V"))
    private void haikalatHost$auxColor(PostPass pass, String sampler, IntSupplier supplier, int width, int height,
                                       Operation<Void> original, @Local(ordinal = 2) RenderTarget target) {
        original.call(pass, sampler, supplier, width, height);
        ((PostPassAccess) pass).haikalatHost$bindAuxiliary(sampler, supplier, target, false);
    }
}
