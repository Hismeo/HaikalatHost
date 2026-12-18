package com.haikalat.host.mixin.update;

import com.haikalat.host.minecraft.lifecycle.Measurements;
import net.minecraft.client.profiling.ClientMetricsSamplersProvider;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.util.profiling.metrics.MetricSampler;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import java.util.Set;

@Mixin(ClientMetricsSamplersProvider.class)
abstract class ClientMetricsMixin {
    @Shadow @Final private LevelRenderer levelRenderer;
    @Shadow @Final private Set<MetricSampler> samplers;

    @Inject(method="registerStaticSamplers",at=@At(value="INVOKE",
            target="Lnet/minecraft/client/renderer/LevelRenderer;getSectionRenderDispatcher()Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher;"),
            cancellable=true)
    private void host$metrics(CallbackInfo ci) {
        if (Measurements.install(levelRenderer,samplers)) ci.cancel();
    }
}
