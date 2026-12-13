package com.haikalat.check.performance.mixin;

import net.minecraft.client.renderer.ShaderInstance;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Map;

@Mixin(ShaderInstance.class)
public interface SamplerMapAccessor {
    @Accessor("samplerMap") Map<String, Object> hostperf$samplers();
}
