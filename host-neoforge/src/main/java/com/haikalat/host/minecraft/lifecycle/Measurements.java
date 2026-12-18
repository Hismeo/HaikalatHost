package com.haikalat.host.minecraft.lifecycle;

import com.haikalat.host.minecraft.access.HostLevel;
import com.mojang.blaze3d.systems.TimerQuery;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.util.profiling.metrics.MetricCategory;
import net.minecraft.util.profiling.metrics.MetricSampler;
import java.util.Set;

/** Supply the game's profiler with the actual queue instead of a dummy SectionRenderDispatcher. */
public final class Measurements {
    public static boolean install(LevelRenderer renderer,Set<MetricSampler> samplers) {
        if (!(renderer instanceof HostLevel view) || view.host$engine()==null) return false;
        var category=MetricCategory.CHUNK_RENDERING_DISPATCHING;
        samplers.add(MetricSampler.create("hostPending",category,()->view.host$engine()==null?0:view.host$engine().stats().pending()));
        samplers.add(MetricSampler.create("hostBuilding",category,()->view.host$engine()==null?0:view.host$engine().stats().builds()));
        samplers.add(MetricSampler.create("hostRetiring",category,()->view.host$engine()==null?0:view.host$engine().stats().retired()));
        if (TimerQuery.getInstance().isPresent()) samplers.add(MetricSampler.create("gpuUtilization",
                MetricCategory.GPU,Minecraft.getInstance(),Minecraft::getGpuUtilization));
        return true;
    }
    private Measurements() {}
}
