package com.haikalat.host.mixin.client;

import com.haikalat.host.client.HostRenderSupport;
import com.haikalat.host.client.Blaze3dCommands;
import com.haikalat.host.client.MinecraftPrograms;
import com.mojang.blaze3d.platform.GlStateManager;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL20;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(GlStateManager.class)
abstract class GlStateManagerMixin {
    @Redirect(method = "_clear", at = @At(value = "INVOKE", target = "Lorg/lwjgl/opengl/GL11;glClear(I)V", remap = false))
    private static void haikalathost$clear(int mask) {
        if (HostRenderSupport.isEnabled()) Blaze3dCommands.clear(mask);
        else GL11.glClear(mask);
    }

    @Redirect(method = "glCreateProgram", at = @At(value = "INVOKE", target = "Lorg/lwjgl/opengl/GL20;glCreateProgram()I", remap = false))
    private static int haikalathost$createProgram() {
        return HostRenderSupport.isEnabled() ? MinecraftPrograms.create() : GL20.glCreateProgram();
    }

    @Redirect(method = "glDeleteProgram", at = @At(value = "INVOKE", target = "Lorg/lwjgl/opengl/GL20;glDeleteProgram(I)V", remap = false))
    private static void haikalathost$deleteProgram(int program) {
        if (HostRenderSupport.isEnabled()) MinecraftPrograms.delete(program);
        else GL20.glDeleteProgram(program);
    }
}
