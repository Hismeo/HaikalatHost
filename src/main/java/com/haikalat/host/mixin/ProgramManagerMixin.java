package com.haikalat.host.mixin;

import com.haikalat.host.resource.ProgramGeneration;
import com.mojang.blaze3d.shaders.ProgramManager;
import com.mojang.blaze3d.shaders.Shader;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ProgramManager.class)
abstract class ProgramManagerMixin {
    // Invalidate before a relink can fail or a deleted name can be reused.
    @Inject(method = {"linkShader", "releaseProgram"}, at = @At("HEAD"))
    private static void haikalatHost$programChanging(Shader shader, CallbackInfo ci) {
        if (shader instanceof ProgramGeneration tracked) tracked.haikalatHost$advanceProgram();
    }
}
