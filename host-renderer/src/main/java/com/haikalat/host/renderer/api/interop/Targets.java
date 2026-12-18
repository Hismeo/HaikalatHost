package com.haikalat.host.renderer.api.interop;

public interface Targets {
    Target find(Target.Slot slot);
    boolean separateTransparency();
    boolean outlines();

    default Target require(Target.Slot slot) {
        Target target = find(slot);
        if (target == null || !target.valid()) throw new IllegalStateException("Missing render target " + slot);
        return target;
    }
}
