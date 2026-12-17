package com.haikalat.host.mixin;

import com.haikalat.host.frontend.scene.LightUpdates;
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(ViewArea.class)
abstract class ViewAreaMixin implements LightUpdates.Access {
    @Unique private LightUpdates haikalatHost$lighting;

    @Override public void haikalatHost$lighting(LightUpdates updates) {
        haikalatHost$lighting = updates;
    }

    @WrapWithCondition(method = "setDirty", require = 0, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSection;setDirty(Z)V"))
    private boolean haikalatHost$mark(RenderSection section, boolean player, int x, int y, int z, boolean requested) {
        var lighting = haikalatHost$lighting;
        return player || lighting == null || lighting.mark(section, x, y, z);
    }
}
