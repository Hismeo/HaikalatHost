package com.haikalat.check.performance.mixin;

import net.minecraft.client.renderer.SectionOcclusionGraph;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

/** A quiet upload queue alone does not prove the background graph has reached the frustum. */
@Mixin(SectionOcclusionGraph.class)
public interface OcclusionStatusAccessor {
    @Accessor("needsFullUpdate") boolean hostperf$invalid();
    @Accessor("fullUpdateTask") Future<?> hostperf$update();
    @Accessor("needsFrustumUpdate") AtomicBoolean hostperf$frustumPending();
}
