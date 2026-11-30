package com.haikalat.check.compat;

import com.haikalat.host.client.PassTarget;
import com.haikalat.host.client.RenderStage;
import com.kaleblangley.haikalat.backend.shader.ShaderProgram;
import com.kaleblangley.haikalat.backend.vertex.VertexAttribute;
import com.kaleblangley.haikalat.core.BlendMode;
import com.kaleblangley.haikalat.core.mesh.Mesh;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL30C;

/** Loaded only in Host cases. Markers verify that world and HUD handoffs remain visible. */
final class HostProbe {
    // Keep the HUD witness outside vanilla status effects and the Cobblemon starter prompt.
    private static final float HUD_Y_FRACTION = 0.25f;
    private static final int HUD_RIGHT_MARGIN = 28;
    static void frame(long frame, String scene) { com.haikalat.host.client.HandoffMetrics.frame(frame, scene); }
    static void write(java.nio.file.Path path) throws java.io.IOException { com.haikalat.host.client.HandoffMetrics.write(path); }
    private Mesh quad;
    private ShaderProgram cyan;

    static void install(CompatProbe probe) {
        var draw = new HostProbe();
        RenderStage.AFTER_PARTICLES.register(context -> {
            if (probe.finished) return;
            try {
            var mc = Minecraft.getInstance();
            if (mc.level == null || mc.player == null || mc.player.tickCount < 5 || !probe.legacyProjection.isFinite()) return;
            var projection = context.view().projection(new Matrix4f());
            var view = context.view().view(new Matrix4f());
            CompatProbe.require(projection.equals(probe.legacyProjection) && view.equals(probe.legacyView), "World matrices diverged");
            var target = Minecraft.useShaderTransparency() ? mc.levelRenderer.getParticlesTarget() : mc.getMainRenderTarget();
            int framebuffer = context.target().framebuffer();
            CompatProbe.require(context.target().equals(PassTarget.current()) && framebuffer == probe.legacyFbo,
                    "Wrong world framebuffer or viewport");
            int depth = GL30C.glGetFramebufferAttachmentParameteri(GL30C.GL_DRAW_FRAMEBUFFER, GL30C.GL_DEPTH_ATTACHMENT,
                    GL30C.GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME);
            CompatProbe.require(depth == probe.legacyDepth && depth > 0, "World depth differs from legacy stage");
            var main = mc.getMainRenderTarget();
            CompatProbe.require((framebuffer == target.frameBufferId && depth == target.getDepthTextureId())
                    || (framebuffer == main.frameBufferId && depth == main.getDepthTextureId()),
                    "Unknown world stage target fbo=" + framebuffer + " depth=" + depth);
            probe.targetBindings.merge("fbo=" + framebuffer + "/depth=" + depth
                    + "/main=" + (framebuffer == main.frameBufferId), 1, Integer::sum);
            draw.prepare();
            var model = projection.mul(view).invert().translate(-0.60f, 0.60f, -0.9f).scale(0.018f);
            context.draw(draw.quad, draw.cyan, model, BlendMode.OPAQUE, true);
            probe.worldFrames++;
            } catch (Throwable error) { probe.captureFailure(error); }
        });
        RenderStage.HUD.register(context -> {
            if (probe.finished) return;
            try {
            var mc = Minecraft.getInstance();
            if (probe.worldFrames == 0) return;
            var projection = context.view().projection(new Matrix4f());
            CompatProbe.require(projection.m23() == 0 && projection.m33() == 1
                    && context.target().framebuffer() == mc.getMainRenderTarget().frameBufferId, "Wrong HUD projection or target");
            var model = new Matrix4f().translation(mc.getWindow().getGuiScaledWidth() - HUD_RIGHT_MARGIN, hudY(mc), 0).scale(3);
            context.draw(draw.quad, draw.cyan, model, BlendMode.OPAQUE, false);
            probe.hudFrames++;
            } catch (Throwable error) { probe.captureFailure(error); }
        });
    }

    private void prepare() {
        if (quad != null) return;
        quad = Mesh.builder().vertices(new float[]{-1,-1,0, 1,-1,0, 1,1,0, -1,1,0}, 3 * Float.BYTES,
                VertexAttribute.builder().index(0).size(3).build()).indices(new int[]{0,1,2, 2,3,0}).build();
        cyan = ShaderProgram.fromSources("""
                #version 460 core
                layout(location=0) in vec3 Position;
                uniform mat4 ProjMat, ViewMat, ModelMat;
                void main() { gl_Position = ProjMat * ViewMat * ModelMat * vec4(Position,1); }
                """, """
                #version 460 core
                out vec4 color;
                void main() { color = vec4(0,1,1,1); }
                """);
    }

    private static int hudY(Minecraft mc) {
        return Math.round(mc.getWindow().getGuiScaledHeight() * HUD_Y_FRACTION);
    }

    static void requireVisible(NativeImage image, Minecraft mc) {
        double scale = mc.getWindow().getGuiScale();
        int x = (int)(image.getWidth() * 0.20), y = (int)(image.getHeight() * 0.20);
        CompatProbe.require(cyanAt(image, x, y), "Host world marker missing at " + x + "," + y);
        int hudX = (int)((mc.getWindow().getGuiScaledWidth() - HUD_RIGHT_MARGIN) * scale);
        int hudY = (int)(hudY(mc) * scale);
        CompatProbe.require(cyanAt(image, hudX, hudY), "Host HUD marker missing at " + hudX + "," + hudY);
    }

    private static boolean cyanAt(NativeImage image, int x, int y) {
        int abgr = image.getPixelRGBA(x, y);
        return (abgr & 255) < 20 && ((abgr >>> 8) & 255) > 128 && ((abgr >>> 16) & 255) > 128;
    }
}
