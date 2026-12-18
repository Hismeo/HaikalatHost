package com.haikalat.host.renderer.api.interop;

/** A borrowed framebuffer. Its attachments and generation form part of the lease. */
public record Target(int framebuffer, int color, int depth, int width, int height, long generation) {
    public enum Slot { MAIN, ITEMS, OUTLINE, TRANSLUCENT, PARTICLES, CLOUDS, WEATHER }
    public boolean valid() { return framebuffer > 0 && color > 0 && width > 0 && height > 0; }
}
