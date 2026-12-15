package com.haikalat.check.performance.mixin;

import net.minecraft.client.renderer.culling.Frustum;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Test-only copy of the actual frustum after offsetToFullyIncludeCameraCube. */
@Mixin(Frustum.class)
public interface FrustumAccessor {
    @Accessor("matrix") Matrix4f hostperf$matrix();
    @Accessor("camX") double hostperf$x();
    @Accessor("camY") double hostperf$y();
    @Accessor("camZ") double hostperf$z();
}
