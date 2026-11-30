package com.haikalat.host.mixin.client;

import com.kaleblangley.haikalat.backend.state.HostGlState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Internal adapter for immutable binding snapshots in the embedded Core 0.28.2. */
@Mixin(value = HostGlState.class, remap = false)
public interface HostGlStateAccessor {
    @Accessor("restored") void haikalathost$setRestored(boolean restored);
}
