package com.haikalat.host.mixin.access;

import net.minecraft.client.particle.BaseAshSmokeParticle;
import net.minecraft.client.particle.FlameParticle;
import net.minecraft.client.particle.RisingParticle;
import net.minecraft.client.particle.SmokeParticle;
import org.spongepowered.asm.mixin.Mixin;

/** Optional inspection of the intermediate classes used by the jetpack particles. */
@Mixin(value = {FlameParticle.class, RisingParticle.class, SmokeParticle.class, BaseAshSmokeParticle.class}, priority = 300)
abstract class JetpackBaseGuardMixin {}
