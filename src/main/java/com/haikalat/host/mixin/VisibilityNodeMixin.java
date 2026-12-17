package com.haikalat.host.mixin;

import com.haikalat.host.frontend.scene.SectionVisibility;
import com.haikalat.host.integration.WorldRendererGuard;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;
import net.minecraft.core.Direction;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

@Mixin(targets = "net.minecraft.client.renderer.SectionOcclusionGraph$Node")
abstract class VisibilityNodeMixin implements SectionVisibility.Path {
    @Shadow @Final protected RenderSection section;
    @Shadow private byte sourceDirections;
    @Shadow byte directions;
    @Unique private boolean haikalatHost$visited;

    @Override public void haikalatHost$visited() { haikalatHost$visited = true; }

    @Override public boolean haikalatHost$opens(Direction source) {
        if (!haikalatHost$visited || sourceDirections == 0 || (sourceDirections & 1 << source.ordinal()) != 0
                || !WorldRendererGuard.stockVisibility()
                || !SectionVisibility.opens(section.getCompiled(), sourceDirections, directions, source)) return false;
        // Collapse further incoming directions until the traversal consumes this node.
        haikalatHost$visited = false;
        return true;
    }
}
