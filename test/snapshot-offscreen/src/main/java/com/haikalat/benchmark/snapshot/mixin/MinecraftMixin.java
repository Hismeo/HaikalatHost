package com.haikalat.benchmark.snapshot.mixin;

import com.haikalat.benchmark.snapshot.OffscreenBenchmark;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
abstract class MinecraftMixin {
    @Unique private static final boolean snapshotBenchEnabled = Boolean.getBoolean("snapshotbench.offscreen");
    @Unique private boolean snapshotBenchStarted;

    @Inject(method = "renderFrame(Z)V", at = @At("TAIL"))
    private void snapshotBenchRun(boolean tick, CallbackInfo callback) {
        if (!snapshotBenchEnabled || snapshotBenchStarted) {
            return;
        }
        Minecraft game = (Minecraft) (Object) this;
        if (!(game.gui.screen() instanceof TitleScreen) || game.gui.overlay() != null) {
            return;
        }
        snapshotBenchStarted = true;
        OffscreenBenchmark.run();
        if (Boolean.getBoolean("snapshotbench.exit")) {
            game.stop();
        }
    }
}
