package com.haikalat.host.mixin;

import com.haikalat.host.frontend.scene.SectionCells;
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
abstract class VisGraphMixin implements SectionCells.Occlusion {
    @Shadow @Final private BitSet bitSet;
    @Shadow private int empty;

    @Override public void haikalatHost$opaqueRow(int y, int z, int bits) {
        // VisGraph stores X, Z, Y. The cursor guarantees one mark per omitted cube.
        int base = (y << 8) | (z << 4);
        empty -= Integer.bitCount(bits);
        while (bits != 0) {
            bitSet.set(base | Integer.numberOfTrailingZeros(bits));
            bits &= bits - 1;
        }
    }

    @Inject(method = "resolve", at = @At("HEAD"), cancellable = true)
    private void haikalatHost$resolve(CallbackInfoReturnable<VisibilitySet> result) {
        if (((Object) this).getClass() == VisGraph.class && bitSet.getClass() == BitSet.class) {
            result.setReturnValue(SectionVisibility.resolve(bitSet, empty));
        }
    }
}
