package com.haikalat.host.minecraft.frame;

import com.haikalat.host.bootstrap.FrameGuard;
import com.haikalat.host.renderer.api.frame.FrameWindow;
import com.mojang.blaze3d.platform.Window;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.logging.LogUtils;
import org.lwjgl.glfw.GLFW;

final class ClientWindow implements FrameWindow {
    private final Window window;

    ClientWindow(Window window) { this.window = window; }

    @Override public boolean canSplit() { return FrameGuard.splitWindow(); }
    @Override public void nativeDisplay() { window.updateDisplay(); }
    @Override public void pollEvents() { RenderSystem.pollEvents(); }

    @Override public void drainGraphics() {
        RenderSystem.replayQueue();
        Tesselator.getInstance().clear();
    }

    @Override public void swap() { GLFW.glfwSwapBuffers(window.getWindow()); }

    @Override public void applyMode() {
        boolean fullscreen = window.isFullscreen();
        if (fullscreen == window.actuallyFullscreen) return;
        boolean vsync = window.vsync;
        window.actuallyFullscreen = fullscreen;
        // Window.updateFullscreen ends in a recursive updateDisplay. Only the next frame
        // has pixels for the resized target, so keep the current frame's single swap.
        try {
            window.setMode();
            window.eventHandler.resizeDisplay();
            window.updateVsync(vsync);
        } catch (Exception failure) {
            LogUtils.getLogger().error("Couldn't toggle fullscreen", failure);
        }
    }
}
