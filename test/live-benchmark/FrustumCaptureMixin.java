package com.haikalat.check.performance.mixin;

import com.haikalat.check.performance.FrustumCapture;
import com.haikalat.check.performance.LiveProbe;
import net.minecraft.client.renderer.SectionOcclusionGraph;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

@Mixin(SectionOcclusionGraph.class)
abstract class FrustumCaptureMixin {
    @Unique private FrustumCapture hostperf$active;

    @Inject(method = "addSectionsInFrustum", at = @At("HEAD"))
    private void hostperf$start(Frustum frustum, List<?> output, CallbackInfo ci) {
        var capture = LiveProbe.frustumCapture();
        hostperf$active = capture != null && capture.begin(frustum) ? capture : null;
    }

    @Redirect(method = "addSectionsInFrustum", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/culling/Frustum;isVisible(Lnet/minecraft/world/phys/AABB;)Z"))
    private boolean hostperf$record(Frustum frustum, AABB box) {
        boolean visible = frustum.isVisible(box);
        if (hostperf$active != null) hostperf$active.observe(box, visible);
        return visible;
    }

    @Inject(method = "addSectionsInFrustum", at = @At("RETURN"))
    private void hostperf$finish(CallbackInfo ci) {
        if (hostperf$active != null) hostperf$active.end();
        hostperf$active = null;
    }
}
