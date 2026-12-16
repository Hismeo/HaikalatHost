package com.haikalat.host.resource;

import com.mojang.blaze3d.pipeline.MainTarget;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;

/** A render-thread lease. It does not own, restore, or delete Minecraft's attachments. */
public record BorrowedTarget(RenderTarget identity, long generation, int framebuffer, int color, int depth,
                             int width, int height, int viewWidth, int viewHeight) {
    /** A foreign target can have observable getters. Never query it to try to establish a lease. */
    public static BorrowedTarget tryCapture(RenderTarget target) {
        if (!(target instanceof TargetGeneration tracked)
                || (target.getClass() != MainTarget.class && target.getClass() != TextureTarget.class)) return null;
        return new BorrowedTarget(target, tracked.haikalatHost$storageGeneration(),
                target.frameBufferId, target.getColorTextureId(), target.getDepthTextureId(),
                target.width, target.height, target.viewWidth, target.viewHeight);
    }

    public boolean isCurrent() {
        return framebuffer > 0 && color > 0 && width > 0 && height > 0
                && viewWidth > 0 && viewHeight > 0 && viewWidth <= width && viewHeight <= height
                && (!identity.useDepth || depth > 0 && depth != color)
                && generation == ((TargetGeneration) identity).haikalatHost$storageGeneration()
                && identity.frameBufferId == framebuffer && identity.getColorTextureId() == color
                && identity.getDepthTextureId() == depth && identity.width == width && identity.height == height
                && identity.viewWidth == viewWidth && identity.viewHeight == viewHeight;
    }
}
