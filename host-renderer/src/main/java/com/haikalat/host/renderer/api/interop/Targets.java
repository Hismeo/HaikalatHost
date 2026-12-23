package com.haikalat.host.renderer.api.interop;

import com.haikalat.host.renderer.api.asset.GlyphRun;

public interface Targets {
    /** Resolve a logical resource key on the graphics owner. Zero means no texture. */
    //TODO 为什么fbo这存这些东西 fku
    default int texture(int key) { return key; }
    //TODO 为什么fbo这存这些东西 fku
    default GlyphRun.Glyph glyph(int key) { throw new IllegalStateException("No font atlas"); }

    Target find(Target.Slot slot);
    boolean separateTransparency();
    boolean outlines();

    default Target require(Target.Slot slot) {
        Target target = find(slot);
        if (target == null || !target.valid()) throw new IllegalStateException("Missing render target " + slot);
        return target;
    }
}
