package com.haikalat.host.renderer.api.frame;

/** Owner-thread boundary. A modified native presenter must retain its original call sites. */
public interface FrameWindow {
    boolean canSplit();
    void nativeDisplay();
    void pollEvents();
    void drainGraphics();
    void swap();
    void applyMode();
}
