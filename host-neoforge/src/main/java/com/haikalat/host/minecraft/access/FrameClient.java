package com.haikalat.host.minecraft.access;

import com.mojang.blaze3d.systems.TimerQuery;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.util.profiling.ProfileResults;

public interface FrameClient {
    boolean host$renderFrame(boolean renderLevel, long startNs, boolean query);
    ProfileResults host$profile();
    void host$pie(GuiGraphics graphics, ProfileResults results);
    void host$frameTime(long ns);
    void host$gpuTime(TimerQuery.FrameProfile result);
}
