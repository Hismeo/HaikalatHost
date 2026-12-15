package com.haikalat.host.renderer.entity;

import com.mojang.blaze3d.vertex.PoseStack;

public interface CubeTarget {
    boolean haikalatHost$writeCube(CubeGeometry mesh, PoseStack.Pose pose, int light, int overlay, int color);
}
