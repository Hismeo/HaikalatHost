package com.haikalat.host.mixin.frame;

import com.mojang.blaze3d.pipeline.RenderTarget;
import org.spongepowered.asm.mixin.Mixin;

/** Post-apply inspection only. A custom blit must keep its original call site. */
@Mixin(value = RenderTarget.class, priority = 300)
abstract class BlitGuardMixin {}
