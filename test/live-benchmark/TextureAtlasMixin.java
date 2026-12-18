package com.haikalat.check.performance.mixin;

import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.InventoryMenu;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Atlas loading uploads the first frame. Hold it across the four visual checkpoints. */
@Mixin(TextureAtlas.class)
abstract class TextureAtlasMixin {
    @Shadow public abstract ResourceLocation location();

    @Inject(method = "cycleAnimationFrames", at = @At("HEAD"), cancellable = true)
    private void hostperf$steadyTerrainSprites(CallbackInfo callback) {
        if (location().equals(InventoryMenu.BLOCK_ATLAS)) callback.cancel();
    }
}
