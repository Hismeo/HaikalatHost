package com.haikalat.host.mixin.client;

import net.minecraft.client.renderer.EffectInstance;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(EffectInstance.class)
public interface EffectInstanceAccessor {
    @Accessor("lastProgramId")
    static void haikalathost$setLastProgram(int program) { throw new AssertionError(); }
}
