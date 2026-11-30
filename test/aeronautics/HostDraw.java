package com.haikalat.check.aero;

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

/** Loaded only in the Host half of the test. Both quads leave the aircraft's pixels untouched. */
final class HostDraw {
    private Mesh quad;
    private ShaderProgram cyan;

    static void install(AeroProbe probe) {
        var draw = new HostDraw();
        RenderStage.AFTER_PARTICLES.register(context -> {
            var mc = Minecraft.getInstance();
            if (mc.level == null || mc.player == null || mc.player.tickCount < 5 || !probe.legacyProjection.isFinite()) return;
            var projection = context.view().projection(new Matrix4f());
            var view = context.view().view(new Matrix4f());
            AeroProbe.require(projection.equals(probe.legacyProjection) && view.equals(probe.legacyView), "World matrices diverged");
            var target = Minecraft.useShaderTransparency() ? mc.levelRenderer.getParticlesTarget() : mc.getMainRenderTarget();
            int framebuffer = context.target().framebuffer();
            AeroProbe.require(context.target().equals(PassTarget.current()) && framebuffer == probe.legacyFbo,
                    "Wrong world framebuffer or viewport");
            int depth = GL30C.glGetFramebufferAttachmentParameteri(GL30C.GL_DRAW_FRAMEBUFFER, GL30C.GL_DEPTH_ATTACHMENT,
                    GL30C.GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME);
            AeroProbe.require(depth == probe.legacyDepth && depth > 0, "World depth differs from legacy stage");
            AeroProbe.require(framebuffer == target.frameBufferId && depth == target.getDepthTextureId(),
                    "Wrong vanilla stage target");
            draw.prepare();
            var model = projection.mul(view).invert().translate(-0.73f, -0.65f, -0.9f).scale(0.018f);
            context.draw(draw.quad, draw.cyan, model, BlendMode.OPAQUE, true);
            probe.worldFrames++; probe.worldFbo = framebuffer; probe.depthAttachment = depth;
        });
        RenderStage.HUD.register(context -> {
            var mc = Minecraft.getInstance();
            if (probe.worldFrames == 0) return;
            var projection = context.view().projection(new Matrix4f());
            AeroProbe.require(projection.m23() == 0 && projection.m33() == 1
                    && context.target().framebuffer() == mc.getMainRenderTarget().frameBufferId, "Wrong HUD projection or target");
            var model = new Matrix4f().translation(mc.getWindow().getGuiScaledWidth() - 28, 28, 0).scale(3);
            context.draw(draw.quad, draw.cyan, model, BlendMode.OPAQUE, false);
            probe.hudFrames++; probe.hudFbo = context.target().framebuffer();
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

    static boolean visible(NativeImage image, Minecraft mc) {
        double scale = mc.getWindow().getGuiScale();
        int x = (int)(image.getWidth() * 0.135), y = (int)(image.getHeight() * 0.825);
        return cyanAt(image, x, y) && cyanAt(image, (int)((mc.getWindow().getGuiScaledWidth() - 28) * scale), (int)(28 * scale));
    }

    private static boolean cyanAt(NativeImage image, int x, int y) {
        int abgr = image.getPixelRGBA(x, y);
        return (abgr & 255) < 20 && ((abgr >>> 8) & 255) > 230 && ((abgr >>> 16) & 255) > 230;
    }
}
