package com.haikalat.check.performance.mixin;

import com.haikalat.check.performance.LiveProbe;
import net.minecraft.client.renderer.ShaderInstance;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import static com.haikalat.check.performance.LiveProbe.Preparation.SHADER_APPLY;

@Mixin(ShaderInstance.class)
abstract class ShaderTimerMixin {
    @Inject(method = "apply", at = @At("HEAD"))
    private void hostperf$applyStart(CallbackInfo ci) { LiveProbe.terrainPreparation(SHADER_APPLY, true); }

    @Inject(method = "apply", at = @At("RETURN"))
    private void hostperf$applyEnd(CallbackInfo ci) { LiveProbe.terrainPreparation(SHADER_APPLY, false); }
}
