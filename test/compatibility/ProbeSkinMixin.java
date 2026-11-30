package com.haikalat.check.compat.mixin;

import com.haikalat.check.compat.CompatProbe;

import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.resources.PlayerSkin;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(PlayerInfo.class)
abstract class ProbeSkinMixin {
    @Inject(method="getSkin",at=@At("HEAD"),cancellable=true)
    private void compatprobe$skin(CallbackInfoReturnable<PlayerSkin> ci) { ci.setReturnValue(CompatProbe.skin()); }
}
