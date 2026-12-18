package com.haikalat.host.mixin.frame;

import com.haikalat.host.bootstrap.FrameGuard;
import com.haikalat.host.minecraft.access.FrameClient;
import com.haikalat.host.minecraft.frame.FrameRuntime;
import com.mojang.blaze3d.systems.TimerQuery;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.util.profiling.ProfileResults;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.gen.Invoker;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = Minecraft.class, priority = 300)
abstract class ClientFrameMixin implements FrameClient {
    @Shadow private ProfileResults fpsPieResults;
    @Shadow private long frameTimeNs;
    @Shadow private TimerQuery.FrameProfile currentFrameProfile;
    @Unique private FrameRuntime host$frames;

    @Override public boolean host$renderFrame(boolean renderLevel, long startNs, boolean query) {
        if (!FrameGuard.ready()) return false;
        if (host$frames == null) host$frames = new FrameRuntime((Minecraft) (Object) this);
        return host$frames.render(renderLevel, startNs, query);
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void host$closeFrame(CallbackInfo ci) {
        if (host$frames != null) host$frames.close();
    }

    @Override public ProfileResults host$profile() { return fpsPieResults; }
    @Override @Invoker("renderFpsMeter") public abstract void host$pie(GuiGraphics graphics, ProfileResults results);
    @Override public void host$frameTime(long ns) { frameTimeNs = ns; }
    @Override public void host$gpuTime(TimerQuery.FrameProfile result) { currentFrameProfile = result; }
}
