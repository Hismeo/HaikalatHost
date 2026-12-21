package com.haikalat.host.mixin.update;

import com.haikalat.host.minecraft.access.BlockEntityRevision;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** The 1.21.1 fastutil table does not expose a structural modification count. */
@Mixin(LevelChunk.class)
public abstract class BlockEntityRevisionMixin implements BlockEntityRevision {
    @Unique private int host$blockEntityRevision;

    @Override public int host$blockEntityRevision() { return host$blockEntityRevision; }

    @Inject(method = {"setBlockEntity", "removeBlockEntity", "clearAllBlockEntities"}, at = @At("HEAD"))
    private void host$changeEntities(CallbackInfo ci) { host$blockEntityRevision++; }

    @Inject(method = "getBlockEntities", at = @At("HEAD"))
    private void host$borrowEntities(CallbackInfoReturnable<?> ci) { host$blockEntityRevision++; }
}
