package com.haikalat.host.mixin;

import com.haikalat.host.frontend.scene.SectionVisibility;
import net.minecraft.client.renderer.chunk.VisGraph;
import net.minecraft.client.renderer.chunk.VisibilitySet;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.BitSet;

@Mixin(VisGraph.class)
abstract class VisGraphMixin {
    @Shadow @Final private BitSet bitSet;
    @Shadow private int empty;

    @Inject(method = "resolve", at = @At("HEAD"), cancellable = true)
    private void haikalatHost$resolve(CallbackInfoReturnable<VisibilitySet> result) {
        if (((Object) this).getClass() == VisGraph.class && bitSet.getClass() == BitSet.class) {
            result.setReturnValue(SectionVisibility.resolve(bitSet, empty));
        }
    }
}
