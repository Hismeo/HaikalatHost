package com.haikalat.host.mixin;

import com.haikalat.host.frontend.blaze3d.LinkedShaderStages;
import com.haikalat.host.integration.HostOptions;
import com.haikalat.host.resource.ProgramGeneration;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.logging.LogUtils;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceProvider;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Slice;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;
import java.util.Map;

@Mixin(ShaderInstance.class)
abstract class ShaderInstanceMixin implements LinkedShaderStages.Samplers {
    @Shadow @Final private int programId;
    @Shadow @Final private Map<String, Object> samplerMap;
    @Shadow @Final private List<String> samplerNames;
    @Shadow @Final private List<Integer> samplerLocations;
    @Shadow public abstract void setSampler(String name, Object textureId);
    @Unique private boolean haikalatHost$stockSamplers;

    @Override public int haikalatHost$unit(String name, int location) {
        if (!haikalatHost$stockSamplers || samplerMap.get(name) == null) return -1;
        int unit = samplerNames.indexOf(name);
        return unit >= 0 && unit < samplerLocations.size() && samplerLocations.get(unit) == location ? unit : -1;
    }

    @Unique private static final String[] haikalatHost$keys = {
            "Sampler0", "Sampler1", "Sampler2", "Sampler3", "Sampler4", "Sampler5",
            "Sampler6", "Sampler7", "Sampler8", "Sampler9", "Sampler10", "Sampler11"
    };

    @Inject(method = "<init>(Lnet/minecraft/server/packs/resources/ResourceProvider;Lnet/minecraft/resources/ResourceLocation;Lcom/mojang/blaze3d/vertex/VertexFormat;)V",
            at = @At("RETURN"))
    private void haikalatHost$linked(ResourceProvider resources, ResourceLocation name, VertexFormat format, CallbackInfo ci) {
        haikalatHost$stockSamplers = ((Object) this).getClass() == ShaderInstance.class
                && ProgramGeneration.originalLink(this)
                && !samplerLocations.isEmpty() && samplerNames.size() == samplerLocations.size()
                && LinkedShaderStages.stockSamplers(resources, name);
        if (HostOptions.DIAGNOSTICS && !samplerLocations.isEmpty()) {
            LogUtils.getLogger().info("Haikalat sampler locations {}: {} ({})", name,
                    haikalatHost$stockSamplers ? "linked" : "external", samplerLocations.size());
        }
    }

    // Only replace the fixed sampler prefix, not the remaining default uniforms. In
    // 1.21.1 the name is an invokedynamic concat. By the setSampler call it already
    // allocated. Still read and set all 12 slots in order, even the inactive ones.
    @ModifyExpressionValue(method = "setDefaultUniforms", at = @At(value = "CONSTANT", args = "intValue=12"),
            slice = @Slice(to = @At(value = "INVOKE", target =
                    "Lcom/mojang/blaze3d/systems/RenderSystem;getShaderTexture(I)I")), allow = 1)
    private int haikalatHost$defaultSamplers(int limit, @Local(ordinal = 0) int slot) {
        if (!haikalatHost$stockSamplers || slot != 0 || limit != haikalatHost$keys.length
                || !ProgramGeneration.originalLink(this)) return limit;
        for (int i = 0; i < limit; i++) setSampler(haikalatHost$keys[i], RenderSystem.getShaderTexture(i));
        return 0;
    }

    @WrapOperation(method = "apply", at = @At(value = "INVOKE", target =
            "Lcom/mojang/blaze3d/shaders/Uniform;glGetUniformLocation(ILjava/lang/CharSequence;)I"))
    private int haikalatHost$samplerLocation(int program, CharSequence name, Operation<Integer> original,
                                             @Local(ordinal = 1) int slot) {
        // updateLocations removes missing names and stores active locations in that same order.
        // apply still uploads every texture unit and resolves its current texture on every call.
        if (haikalatHost$stockSamplers && ProgramGeneration.originalLink(this)
                && program == programId && samplerNames.size() == samplerLocations.size()
                && samplerNames.get(slot) == name) return samplerLocations.get(slot);
        return original.call(program, name);
    }
}
