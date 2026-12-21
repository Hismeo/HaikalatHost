package com.haikalat.host.mixin.access;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;

/** Optional targets for the bootstrap verifier. No Mekanism linkage or bytecode changes. */
@Pseudo
@Mixin(targets = {"mekanism.client.particle.JetpackFlameParticle", "mekanism.client.particle.JetpackSmokeParticle",
        "mekanism.client.particle.RadiationParticle"},
        remap = false, priority = 300)
abstract class JetpackGuardMixin {}
