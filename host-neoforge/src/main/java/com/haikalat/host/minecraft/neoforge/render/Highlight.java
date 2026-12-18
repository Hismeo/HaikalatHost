package com.haikalat.host.minecraft.neoforge.render;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.world.phys.HitResult;
import net.neoforged.neoforge.client.ClientHooks;

public final class Highlight {
    public static boolean cancelled(LevelRenderer level, Camera camera,HitResult hit,DeltaTracker delta,
                                    PoseStack pose, MultiBufferSource output) {
        return ClientHooks.onDrawHighlight(level,camera,hit,delta,pose,output);
    }
    private Highlight() {}
}
