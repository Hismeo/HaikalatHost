package com.haikalat.host.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(PoseStack.Pose.class)
public interface ModelPoseAccessor {
    @Accessor("trustedNormals") boolean haikalatHost$trustedNormals();
    @Accessor("trustedNormals") void haikalatHost$trustedNormals(boolean trusted);
}
