package com.haikalat.check.performance.mixin;

import com.haikalat.check.performance.LiveProbe;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientChunkCache;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import static com.haikalat.check.performance.LiveProbe.Preparation.*;

/** Measure the parts of a swap-to-swap interval outside NeoForge's render-frame events. */
@Mixin(Minecraft.class)
abstract class FrameTimerMixin {
    @Inject(method = "runTick", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Minecraft;runAllTasks()V"))
    private void hostperf$tasksStart(CallbackInfo ci) { LiveProbe.terrainPreparation(CLIENT_TASKS, true); }

    @Inject(method = "runTick", at = @At(value = "INVOKE", shift = At.Shift.AFTER,
            target = "Lnet/minecraft/client/Minecraft;runAllTasks()V"))
    private void hostperf$tasksEnd(CallbackInfo ci) { LiveProbe.terrainPreparation(CLIENT_TASKS, false); }

    @Inject(method = "runTick", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Minecraft;tick()V"))
    private void hostperf$tickStart(CallbackInfo ci) { LiveProbe.terrainPreparation(CLIENT_TICKS, true); }

    @Inject(method = "runTick", at = @At(value = "INVOKE", shift = At.Shift.AFTER,
            target = "Lnet/minecraft/client/Minecraft;tick()V"))
    private void hostperf$tickEnd(CallbackInfo ci) { LiveProbe.terrainPreparation(CLIENT_TICKS, false); }

    @Inject(method = "runTick", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/systems/RenderSystem;clear(IZ)V"))
    private void hostperf$clearStart(CallbackInfo ci) { LiveProbe.terrainPreparation(FRAME_CLEAR, true); }

    @Inject(method = "runTick", at = @At(value = "INVOKE", shift = At.Shift.AFTER,
            target = "Lcom/mojang/blaze3d/systems/RenderSystem;clear(IZ)V"))
    private void hostperf$clearEnd(CallbackInfo ci) { LiveProbe.terrainPreparation(FRAME_CLEAR, false); }

    @Inject(method = "runTick", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/pipeline/RenderTarget;blitToScreen(II)V"))
    private void hostperf$blitStart(CallbackInfo ci) { LiveProbe.terrainPreparation(SCREEN_BLIT, true); }

    @Inject(method = "runTick", at = @At(value = "INVOKE", shift = At.Shift.AFTER,
            target = "Lcom/mojang/blaze3d/pipeline/RenderTarget;blitToScreen(II)V"))
    private void hostperf$blitEnd(CallbackInfo ci) { LiveProbe.terrainPreparation(SCREEN_BLIT, false); }
}

/** SWAP_BUFFERS is a child of DISPLAY. Chunk operations can be children of client tasks or ticks. */
@Mixin(RenderSystem.class)
abstract class PresentTimerMixin {
    @Inject(method = "flipFrame", at = @At(value = "INVOKE", target = "Lorg/lwjgl/glfw/GLFW;glfwSwapBuffers(J)V"))
    private static void hostperf$swapStart(CallbackInfo ci) { LiveProbe.terrainPreparation(SWAP_BUFFERS, true); }

    @Inject(method = "flipFrame", at = @At(value = "INVOKE", shift = At.Shift.AFTER,
            target = "Lorg/lwjgl/glfw/GLFW;glfwSwapBuffers(J)V"))
    private static void hostperf$swapEnd(CallbackInfo ci) { LiveProbe.terrainPreparation(SWAP_BUFFERS, false); }
}

@Mixin(ClientChunkCache.class)
abstract class ChunkTimerMixin {
    @Inject(method = "replaceWithPacketData", at = @At("HEAD"))
    private void hostperf$receiveStart(CallbackInfoReturnable<?> ci) { LiveProbe.terrainPreparation(CHUNK_RECEIVE, true); }

    @Inject(method = "replaceWithPacketData", at = @At("RETURN"))
    private void hostperf$receiveEnd(CallbackInfoReturnable<?> ci) { LiveProbe.terrainPreparation(CHUNK_RECEIVE, false); }

    @Inject(method = "drop", at = @At("HEAD"))
    private void hostperf$dropStart(CallbackInfo ci) { LiveProbe.terrainPreparation(CHUNK_DROP, true); }

    @Inject(method = "drop", at = @At("RETURN"))
    private void hostperf$dropEnd(CallbackInfo ci) { LiveProbe.terrainPreparation(CHUNK_DROP, false); }
}
