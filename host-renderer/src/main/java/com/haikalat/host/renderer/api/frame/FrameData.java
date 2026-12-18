package com.haikalat.host.renderer.api.frame;

import org.joml.Matrix4f;

/** Values live until their pass completes on the owner thread. Matrices are borrowed read-only. */
public final class FrameData {
    public record Tick(boolean renderLevel, long startNs, boolean query) {}
    public record Focus(boolean inactive, long nowMs, long lastActiveMs) {}

    public record Scene(boolean visible, boolean loaded, boolean level, int width, int height,
                        int mouseX, int mouseY, float partial, float uiPartial, float delta) {
        public boolean world(Tick tick) { return loaded && level && tick.renderLevel(); }
    }

    public record View(boolean outline, Matrix4f view, Matrix4f projection, Matrix4f culling, long worldTime) {}

    public enum HandMode { NONE, PANORAMA, VISIBLE }
    public enum Side { MAIN, OFF }
    public record Arm(Side side, float swing, float equip) {}
    public record Hands(Matrix4f projection, boolean awake, int light, float pitch,
                        float pitchBob, float yawBob, boolean main, boolean off, float mainSwing, float offSwing) {
        public boolean items() { return main || off; }
    }

    public record Ui(float width, float height, float farPlane) {}
    public record Hud(float confusion, boolean activation) {}
    public enum Surface { NONE, OVERLAY, SCREEN }
    public record Present(int width, int height, int color) {}

    private FrameData() {}
}
