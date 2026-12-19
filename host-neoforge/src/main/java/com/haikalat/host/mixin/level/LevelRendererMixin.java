package com.haikalat.host.mixin.level;

import com.haikalat.host.minecraft.access.HostLevel;
import com.haikalat.host.minecraft.lifecycle.WorldRuntime;
import com.haikalat.host.minecraft.lifecycle.WorldSource;
import com.haikalat.host.renderer.api.HostRenderer;
import com.haikalat.host.renderer.api.input.SectionInput.Change;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.PostChain;
import net.minecraft.client.renderer.RenderBuffers;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.BlockDestructionProgress;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.SortedSet;
import java.util.function.Consumer;

@Mixin(value = LevelRenderer.class, priority = 500)
abstract class LevelRendererMixin implements HostLevel, WorldSource {
    @Shadow @Final private Minecraft minecraft;
    @Shadow @Final private RenderBuffers renderBuffers;
    @Shadow @Final private Long2ObjectMap<SortedSet<BlockDestructionProgress>> destructionProgress;
    @Shadow private ClientLevel level;
    @Shadow private PostChain transparencyChain;
    @Shadow private int lastViewDistance;
    @Shadow private boolean outlineEffectRequested;
    @Shadow private int renderedEntities;
    @Shadow private int culledEntities;
    @Unique private final WorldRuntime host$runtime = new WorldRuntime();

    @Override public HostRenderer host$engine() { return host$runtime.engine(); }
    @Override public WorldRuntime host$world() { return host$runtime; }
    @Override public Long2ObjectMap<SortedSet<BlockDestructionProgress>> host$destruction() {
        return destructionProgress;
    }
    @Override public void host$distance(int distance) { lastViewDistance = distance; }
    @Override public boolean host$separate() { return transparencyChain != null; }
    @Override public void host$counts(int rendered, int culled) {
        renderedEntities = rendered;
        culledEntities = culled;
    }
    @Override public boolean host$consumeOutline() {
        boolean result = outlineEffectRequested;
        outlineEffectRequested = false;
        return result;
    }

    @WrapMethod(method = "renderLevel")
    private void host$view(DeltaTracker delta, boolean outline, Camera camera, GameRenderer renderer, LightTexture light,
                           Matrix4f view, Matrix4f projection, Operation<Void> original) {
        if (host$engine() == null) {
            original.call(delta, outline, camera, renderer, light, view, projection);
            return;
        }
        host$runtime.render(minecraft, (LevelRenderer) (Object) this, renderBuffers, delta, outline, camera,
                renderer, light, view, projection);
    }

    @Inject(method = {"setLevel", "close"}, at = @At("HEAD"))
    private void host$release(CallbackInfo ci) { host$runtime.close(); }

    @Inject(method = "onResourceManagerReload", at = @At("HEAD"))
    private void host$reload(CallbackInfo ci) { host$runtime.reload(); }

    @Inject(method = "allChanged", at = @At("HEAD"), cancellable = true)
    private void host$reset(CallbackInfo ci) {
        if (host$runtime.reset(minecraft, (LevelRenderer) (Object) this, level, renderBuffers)) ci.cancel();
    }

    @Inject(method = "setSectionDirtyWithNeighbors", at = @At("HEAD"), cancellable = true)
    private void host$light(int x, int y, int z, CallbackInfo ci) {
        if (host$runtime.changed(Change.LIGHT, x, y, z)) ci.cancel();
    }

    @Inject(method = "setSectionDirty(IIIZ)V", at = @At("HEAD"), cancellable = true)
    private void host$dirty(int x, int y, int z, boolean player, CallbackInfo ci) {
        if (host$runtime.changed(player ? Change.URGENT : Change.DIRTY, x, y, z)) ci.cancel();
    }

    @Inject(method = "onChunkLoaded", at = @At("HEAD"), cancellable = true)
    private void host$loaded(ChunkPos pos, CallbackInfo ci) {
        if (host$runtime.changed(Change.LOAD, pos.x, 0, pos.z)) ci.cancel();
    }

    @Inject(method = "needsUpdate", at = @At("HEAD"), cancellable = true)
    private void host$invalidate(CallbackInfo ci) {
        if (host$runtime.changed(Change.VISIBILITY, 0, 0, 0)) ci.cancel();
    }

    @Inject(method = "isSectionCompiled", at = @At("HEAD"), cancellable = true)
    private void host$compiled(BlockPos p, CallbackInfoReturnable<Boolean> result) {
        if (host$engine() != null) {
            result.setReturnValue(host$engine().compiled(p.getX() >> 4, p.getY() >> 4, p.getZ() >> 4));
        }
    }

    @Inject(method = "hasRenderedAllSections", at = @At("HEAD"), cancellable = true)
    private void host$ready(CallbackInfoReturnable<Boolean> result) {
        if (host$engine() != null) result.setReturnValue(host$engine().ready());
    }

    @Inject(method = "getSectionStatistics", at = @At("HEAD"), cancellable = true)
    private void host$stats(CallbackInfoReturnable<String> result) {
        if (host$engine() != null) result.setReturnValue(host$runtime.statistics(lastViewDistance));
    }

    @Inject(method = "getTotalSections", at = @At("HEAD"), cancellable = true)
    private void host$count(CallbackInfoReturnable<Double> result) {
        if (host$engine() != null) result.setReturnValue((double) host$engine().stats().sections());
    }

    @Inject(method = "countRenderedSections", at = @At("HEAD"), cancellable = true)
    private void host$rendered(CallbackInfoReturnable<Integer> result) {
        if (host$engine() != null) result.setReturnValue(host$engine().stats().rendered());
    }

    @Inject(method = "iterateVisibleBlockEntities", at = @At("HEAD"), cancellable = true)
    private void host$iterate(Consumer<BlockEntity> consumer, CallbackInfo ci) {
        if (host$engine() != null) { host$runtime.forEach(consumer); ci.cancel(); }
    }
}
