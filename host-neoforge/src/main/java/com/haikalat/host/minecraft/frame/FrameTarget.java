package com.haikalat.host.minecraft.frame;

import com.haikalat.host.minecraft.blaze3d.NativeTargets;
import com.haikalat.host.minecraft.model.TextureKeys;
import com.haikalat.host.renderer.api.interop.Target;
import com.haikalat.host.renderer.api.interop.Target.Slot;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexSorting;
import net.minecraft.client.Minecraft;
import org.joml.Matrix4f;

/** Reacquire resized targets at barriers. GUI layers share a projection until the next UI pass. */
final class FrameTarget {
    private final NativeTargets targets;
    private final Minecraft client;
    private Target main;
    private Matrix4f uiProjection;

    FrameTarget(Minecraft client) {
        this.client = client;
        targets = new NativeTargets(client, client.levelRenderer, new TextureKeys());
    }

    void verify() {
        // Check attachment names on each boundary, query the driver only when the target changes.
        Target current = targets.find(Slot.MAIN);
        if (current == null || current != main) {
            targets.verify(Slot.MAIN);
            main = current;
        }
        client.getMainRenderTarget().bindWrite(true);
    }

    void ui(Matrix4f projection) {
        uiProjection = projection;
        RenderSystem.setProjectionMatrix(projection, VertexSorting.ORTHOGRAPHIC_Z);
    }

    void resumeUi() {
        resume(uiProjection, VertexSorting.ORTHOGRAPHIC_Z);
    }

    void resumeWorld(Matrix4f projection) {
        resume(projection, VertexSorting.DISTANCE_TO_ORIGIN);
        RenderSystem.enableDepthTest();
        RenderSystem.depthMask(true);
        RenderSystem.enableCull();
        RenderSystem.setShaderColor(1, 1, 1, 1);
    }

    private void resume(Matrix4f projection, VertexSorting sorting) {
        verify();
        if (RenderSystem.getVertexSorting() != sorting || !RenderSystem.getProjectionMatrix().equals(projection)) {
            RenderSystem.setProjectionMatrix(projection, sorting);
        }
    }
}
