package com.haikalat.host.mixin.level;

import net.neoforged.neoforge.client.BlockEntityRenderBoundsDebugRenderer;
import net.neoforged.neoforge.client.ParticleBoundsDebugRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;

/** The plugin guards the two stock debug branches only after all injections are visible. */
@Pseudo
@Mixin(value = {BlockEntityRenderBoundsDebugRenderer.class, ParticleBoundsDebugRenderer.class},
        priority = 300, remap = false)
abstract class PlatformStageMixin {}
