package com.haikalat.host.minecraft.access;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Camera;
import net.minecraft.client.gui.GuiGraphics;

public interface GameAccess {
    long host$lastActive();
    void host$lastActive(long time);
    void host$distance(float distance);
    int host$confusionTick();
    boolean host$renderHand();
    boolean host$effectActive();
    double host$fov(Camera camera, float partial, boolean world);
    boolean host$outline();
    void host$hurt(PoseStack pose, float partial);
    void host$bob(PoseStack pose, float partial);
    void host$screenshot();
    void host$confusion(GuiGraphics graphics, float intensity);
    void host$activation(GuiGraphics graphics, float partial);
}
