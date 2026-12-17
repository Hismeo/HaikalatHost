package com.haikalat.host.mixin;

import com.haikalat.host.frontend.scene.SectionVisibility;
import com.haikalat.host.integration.HostOptions;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.client.renderer.SectionOcclusionGraph;
import net.minecraft.core.Direction;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;

import java.util.Queue;

@Mixin(SectionOcclusionGraph.class)
abstract class OcclusionGraphMixin {
    @ModifyExpressionValue(method = "runUpdates", require = 0, at = @At(value = "INVOKE",
            target = "Ljava/util/Queue;poll()Ljava/lang/Object;"))
    private Object haikalatHost$visit(Object node) {
        if (node instanceof SectionVisibility.Path path) path.haikalatHost$visited();
        return node;
    }

    @WrapOperation(method = "runUpdates", require = 0, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/SectionOcclusionGraph$Node;addSourceDirection(Lnet/minecraft/core/Direction;)V"))
    private void haikalatHost$source(@Coerce Object node, Direction direction, Operation<Void> original,
                                    @Local(argsOnly = true) Queue<Object> queue, @Local(argsOnly = true) boolean smartCull) {
        boolean revisit = smartCull && node instanceof SectionVisibility.Path path && path.haikalatHost$opens(direction);
        original.call(node, direction);
        if (revisit) {
            // Keep the existing queue, frustum, distance test, ray checks and node deduplication.
            queue.add(node);
            if (HostOptions.TERRAIN_STATS) SectionVisibility.revisited();
        }
    }
}
