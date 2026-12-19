package com.haikalat.check.performance.mixin;

import com.haikalat.check.performance.LiveProbe;
import com.haikalat.check.performance.VisualClock;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Same bounds as the world call in LevelTimerMixin, including light setup and collection. */
@Pseudo
@Mixin(targets = "com.haikalat.host.minecraft.frame.ClientDrawer", remap = false)
abstract class FrameTimerMixin {
    @Unique private VisualClock hostperf$clock;
    @Unique private boolean hostperf$sawLightmap;

    // Older frame implementations do not have a separate light upload.
    @Inject(method = "uploadLight", at = @At("RETURN"), require = 0)
    private void hostperf$lightmapUploaded(CallbackInfo ci) {
        if (!hostperf$sawLightmap) {
            hostperf$sawLightmap = true;
            if (Boolean.getBoolean("hostperf.verifySemantics")) System.out.println("HOSTPERF CPU lightmap uploaded");
        }
    }

    @Inject(method = "lightmap", at = @At("HEAD"))
    private void hostperf$beforeWorld(CallbackInfoReturnable<Integer> ci) {
        LiveProbe.levelStart();
        if (VisualClock.FIXED) hostperf$clock = new VisualClock(Minecraft.getInstance().levelRenderer);
    }

    @ModifyVariable(method = "lightmap", at = @At("HEAD"), argsOnly = true, ordinal = 0)
    private float hostperf$worldTime(float partial) { return VisualClock.FIXED ? 0 : partial; }

    @ModifyVariable(method = "lightmap", at = @At("HEAD"), argsOnly = true, ordinal = 0)
    private long hostperf$shaderTime(long ticks) { return VisualClock.OBJECTS ? 100 : ticks; }

    // Restore the real clock before the collector samples tick and frustum for AFTER_LEVEL.
    @Inject(method = "world", at = @At("RETURN"))
    private void hostperf$afterWorld(CallbackInfo ci) {
        if (hostperf$clock != null) {
            hostperf$clock.close();
            hostperf$clock = null;
        }
        LiveProbe.levelEnd();
    }
}
