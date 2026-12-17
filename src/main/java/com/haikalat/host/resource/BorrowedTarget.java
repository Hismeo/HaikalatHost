package com.haikalat.host.resource;

import com.kaleblangley.haikalat.core.presentation.PresentationTarget;
import com.mojang.blaze3d.pipeline.MainTarget;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;

/** A render-thread lease. It does not own, restore, or delete Minecraft's attachments. */
public record BorrowedTarget(RenderTarget identity, long generation, int framebuffer, int color, int depth,
                             int width, int height, int viewWidth, int viewHeight, PresentationTarget presentation) {
    /** A foreign target can have observable getters. Never query it to try to establish a lease. */
    public static BorrowedTarget tryCapture(RenderTarget target) {
        if (!(target instanceof TargetGeneration tracked)
                || (target.getClass() != MainTarget.class && target.getClass() != TextureTarget.class)) return null;
        long generation = tracked.haikalatHost$storageGeneration();
        int fbo = target.frameBufferId, width = target.width, height = target.height;
        if (fbo <= 0 || width <= 0 || height <= 0 || generation < 0) return null;
        // Ordered passes borrow the already-bound FBO. Only the post graph needs texture descriptors.
        var presentation = PresentationTarget.borrowed(fbo, null, null, width, height, generation);
        return new BorrowedTarget(target, generation, fbo, target.getColorTextureId(), target.getDepthTextureId(),
                width, height, target.viewWidth, target.viewHeight, presentation);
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
