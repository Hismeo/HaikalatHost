package com.haikalat.host.mixin;

import com.haikalat.host.frontend.scene.BiomeColorSampler;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.util.CubicSampler;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(ClientLevel.class)
abstract class LevelSkyColorMixin {
    @WrapOperation(method = "getSkyColor", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/util/CubicSampler;gaussianSampleVec3(Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/util/CubicSampler$Vec3Fetcher;)Lnet/minecraft/world/phys/Vec3;"))
    private Vec3 haikalatHost$skyColor(Vec3 position, CubicSampler.Vec3Fetcher fetcher, Operation<Vec3> original) {
        return position.getClass() == Vec3.class ? BiomeColorSampler.sample(position, fetcher) : original.call(position, fetcher);
    }
}
