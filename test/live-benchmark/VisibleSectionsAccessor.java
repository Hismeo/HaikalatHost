package com.haikalat.check.performance.mixin;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.SectionOcclusionGraph;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(LevelRenderer.class)
public interface VisibleSectionsAccessor {
    @Accessor("ticks")
    void hostperf$ticks(int value);

    @Accessor("viewArea")
    ViewArea hostperf$viewArea();

    @Accessor("visibleSections")
    ObjectArrayList<RenderSection> hostperf$visibleSections();

    @Accessor("sectionOcclusionGraph")
    SectionOcclusionGraph hostperf$occlusion();
}
