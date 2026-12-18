package com.haikalat.host.renderer.resource.mesh;

/** Worst case for reuse: every part has a different linear transform. */
public final class MotionPreset extends PosePreset {
    @Override public String id() { return "host-motion"; }
    @Override protected boolean moving() { return true; }
}
