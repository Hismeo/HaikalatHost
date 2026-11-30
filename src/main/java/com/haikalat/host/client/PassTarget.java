package com.haikalat.host.client;

import com.mojang.blaze3d.systems.RenderSystem;

import static org.lwjgl.opengl.GL11C.*;
import static org.lwjgl.opengl.GL30C.*;

/** The draw FBO supplies both color and depth attachments. Viewport coordinates are framebuffer pixels. */
public record PassTarget(int framebuffer, int x, int y, int width, int height) {
    public PassTarget {
        if (framebuffer < 0 || width < 0 || height < 0) {
            throw new IllegalArgumentException("Invalid draw framebuffer or viewport size");
        }
    }

    public static PassTarget current() {
        RenderSystem.assertOnRenderThread();
        int[] viewport = new int[4];
        glGetIntegerv(GL_VIEWPORT, viewport);
        return new PassTarget(glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING),
                viewport[0], viewport[1], viewport[2], viewport[3]);
    }
}
