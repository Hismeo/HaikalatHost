package com.haikalat.host.mixin;

import com.haikalat.host.resource.ProgramGeneration;
import net.minecraft.client.renderer.EffectInstance;
import net.minecraft.client.renderer.ShaderInstance;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin({ShaderInstance.class, EffectInstance.class})
abstract class LinkedProgramMixin implements ProgramGeneration {
    @Unique private long haikalatHost$programGeneration;

    @Override public void haikalatHost$advanceProgram() { haikalatHost$programGeneration++; }
    @Override public long haikalatHost$programGeneration() { return haikalatHost$programGeneration; }
}
