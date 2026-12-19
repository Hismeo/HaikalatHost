package com.haikalat.host.mixin.frame;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.Window;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.renderer.LightTexture;
import org.spongepowered.asm.mixin.Mixin;

/** Inspection only. Preserve modified lightmap, blit and presentation call sites. */
@Mixin(value = {RenderTarget.class, Window.class, RenderSystem.class, LightTexture.class}, priority = 300)
abstract class BlitGuardMixin {}
