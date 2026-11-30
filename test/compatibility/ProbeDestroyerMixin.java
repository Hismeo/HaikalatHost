package com.haikalat.check.compat.mixin;

import com.haikalat.check.compat.CompatProbe;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Confluence draws its multipart Destroyer from the AFTER_ENTITIES event. */
@Pseudo
@Mixin(targets="org.confluence.mod.client.renderer.entity.DestroyerRenderer", remap=false)
abstract class ProbeDestroyerMixin {
    @Inject(method="renderSection", at=@At(value="INVOKE", target="Lcom/mojang/blaze3d/vertex/PoseStack;pushPose()V"))
    private void compatprobe$visibleSection(Entity entity, PoseStack poses, MultiBufferSource buffers,
                                            Frustum frustum, Vec3 camera, float partialTick, CallbackInfo ci) {
        CompatProbe.rendered(entity);
    }
}
