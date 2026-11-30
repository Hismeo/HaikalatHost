package com.haikalat.check;

import com.haikalat.host.client.Blaze3dRenderStage;
import com.haikalat.host.client.PassTarget;
import com.haikalat.host.client.RenderContext;
import com.haikalat.host.client.RenderStage;
import com.haikalat.host.client.RenderView;
import com.kaleblangley.haikalat.backend.shader.ShaderProgram;
import com.kaleblangley.haikalat.backend.vertex.VertexAttribute;
import com.kaleblangley.haikalat.core.BlendMode;
import com.kaleblangley.haikalat.core.mesh.Mesh;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexSorting;
import com.mojang.logging.LogUtils;
import net.minecraft.client.GraphicsStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.AccessibilityOnboardingScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.opengl.GL45C;
import org.lwjgl.system.MemoryStack;

import java.util.ArrayList;
import java.util.List;

import static org.lwjgl.opengl.GL11C.*;
import static org.lwjgl.opengl.GL13C.*;
import static org.lwjgl.opengl.GL30C.*;

/** Drives the actual level event, buffer source, HUD and both graphics target layouts. */
@Mod("stagecheck")
public final class StageCheck {
    private static final String WORLD = "Render stage check";
    private final long started = System.nanoTime();
    private final List<AutoCloseable> registrations = new ArrayList<>();
    private LifecycleCheck lifecycle;
    private boolean openedWorld;
    private int modesChecked;
    private Mesh quad;
    private ShaderProgram blue;
    private RenderTarget shadow;
    private PassTarget worldTarget;
    private Matrix4f projection, view;
    private RenderLevelStageEvent legacyEvent;
    private RenderView sharedView;
    private RenderContext.Model sharedModel;

    public StageCheck() {
        NeoForge.EVENT_BUS.addListener(this::tick);
        NeoForge.EVENT_BUS.addListener(this::legacyWorld);
        registrations.add(RenderStage.AFTER_PARTICLES.register(this::worldEffect));
        registrations.add(RenderStage.AFTER_PARTICLES.register(context -> {
            if (legacyEvent != null) require(context.view() == sharedView, "world listeners received different views");
        }));
        registrations.add(RenderStage.HUD.register(this::hud));
        registrations.add(RenderStage.SHADOW.register(context -> context.draw(quad, blue, sharedModel, BlendMode.OPAQUE, true)));
    }

    private void tick(ClientTickEvent.Post tick) {
        Minecraft game = Minecraft.getInstance();
        if (lifecycle != null) {
            lifecycle.tick(game);
            return;
        }
        require(System.nanoTime() - started < 180_000_000_000L, "timed out waiting for world and HUD");
        if (!openedWorld && game.getOverlay() == null
                && (game.screen instanceof TitleScreen || game.screen instanceof AccessibilityOnboardingScreen)) {
            openedWorld = true;
            game.options.pauseOnLostFocus = false;
            game.options.renderDistance().set(2);
            game.options.simulationDistance().set(5);
            game.options.graphicsMode().set(GraphicsStatus.FANCY);
            TerrainShaderCheck.verify();
            TerrainUploadCheck.verify();
            createResources();
            var flows = game.createWorldOpenFlows();
            if (game.getLevelSource().levelExists(WORLD)) {
                flows.openWorld(WORLD, () -> { throw new AssertionError("Could not open the check world"); });
            } else {
                flows.createFreshLevel(WORLD, new LevelSettings(WORLD, GameType.CREATIVE, false, Difficulty.PEACEFUL,
                        false, new GameRules(), WorldDataConfiguration.DEFAULT), new WorldOptions(42L, false, false),
                        WorldPresets::createNormalWorldDimensions, game.screen);
            }
        } else if (modesChecked == 1 && !Minecraft.useShaderTransparency()) {
            game.options.graphicsMode().set(GraphicsStatus.FABULOUS);
            game.levelRenderer.allChanged();
        } else if (modesChecked == 2) {
            modesChecked++;
            for (var registration : registrations) {
                try { registration.close(); }
                catch (Exception e) { throw new IllegalStateException("Could not close stage-check registration", e); }
            }
            registrations.clear();
            shadow.destroyBuffers();
            blue.close();
            quad.close();
            if (Boolean.getBoolean("haikalathost.stageLifecycleCheck")) lifecycle = new LifecycleCheck();
            else game.stop();
        }
    }

    private void legacyWorld(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_PARTICLES || modesChecked >= 2
                || Minecraft.useShaderTransparency() != (modesChecked == 1)) return;
        var game = Minecraft.getInstance();
        // GameRenderer interpolates FOV from zero when a level opens. This fixture unprojects
        // screen coordinates and needs a camera with an invertible, finite perspective matrix.
        if (!event.getProjectionMatrix().isFinite() || event.getProjectionMatrix().determinant() == 0f) {
            require(game.player != null && game.player.tickCount < 5, "invalid projection after camera startup");
            LogUtils.getLogger().info("Stage check waiting for the first invertible world projection");
            return;
        }
        var expected = Minecraft.useShaderTransparency() ? game.levelRenderer.getParticlesTarget() : game.getMainRenderTarget();
        worldTarget = PassTarget.current();
        require(worldTarget.framebuffer() == expected.frameBufferId, "unexpected world FBO");
        require(attachment(GL_COLOR_ATTACHMENT0) == expected.getColorTextureId()
                && attachment(GL_DEPTH_ATTACHMENT) == expected.getDepthTextureId(), "wrong world attachments");
        legacyEvent = event;
        projection = new Matrix4f(event.getProjectionMatrix());
        view = new Matrix4f(event.getModelViewMatrix());
        var consumeView = new Matrix4f(view).translate(1.5f, -2f, 0f);
        RenderSystem.disableScissor();
        RenderSystem.enableDepthTest();
        RenderSystem.depthFunc(GL_LEQUAL);
        RenderSystem.depthMask(true);
        RenderSystem.colorMask(true, true, true, true);
        RenderSystem.setShaderColor(1, 1, 1, 1);
        glClearBufferfv(GL_COLOR, 0, new float[]{0, 0, 0, 1});
        glClearBufferfv(GL_DEPTH, 0, new float[]{1});
        var pose = event.getPoseStack();
        pose.pushPose();
        try {
            pose.translate(2, 3, -1);
            var toLocal = new Matrix4f(projection).mul(consumeView).mul(pose.last().pose()).invert();
            var vertices = game.renderBuffers().bufferSource().getBuffer(RenderType.debugQuads());
            for (int[] corner : new int[][]{{-1, -1}, {1, -1}, {1, 1}, {-1, 1}}) {
                var p = toLocal.transformProject(new Vector3f(corner[0] * 0.4f, corner[1] * 0.4f, 0.2f));
                require(p.isFinite(), "could not unproject the legacy quad");
                vertices.addVertex(pose.last(), p.x, p.y, p.z).setColor(255, 0, 0, 128);
            }
        } finally {
            pose.popPose();
        }
        RenderSystem.getModelViewStack().set(consumeView);
        RenderSystem.applyModelViewMatrix();
        // The legacy batch still needs its applied matrices. The Host snapshot must survive reuse of the event inputs.
        RenderSystem.setProjectionMatrix(projection, VertexSorting.DISTANCE_TO_ORIGIN);
        event.getProjectionMatrix().zero();
        event.getModelViewMatrix().zero();
        dirtyGl();
    }

    private void worldEffect(RenderContext context) {
        if (legacyEvent == null) return;
        sharedView = context.view();
        require(sharedView.projection(new Matrix4f()).equals(projection)
                && sharedView.view(new Matrix4f()).equals(view)
                && sharedView.origin().equals(legacyEvent.getCamera().getPosition()), "incorrect world snapshot");
        legacyEvent.getProjectionMatrix().set(projection);
        legacyEvent.getModelViewMatrix().set(view);
        require(context.target().equals(worldTarget) && PassTarget.current().equals(worldTarget), "world target leaked");
        expectCenter(worldTarget, 128, 0, 0, 0.6f);
        if (sharedModel != null) {
            try {
                context.draw(quad, blue, sharedModel, BlendMode.OPAQUE, true);
                throw new AssertionError("model handle survived a frame boundary");
            } catch (IllegalArgumentException expected) {
                // The next frame can reuse the same arena offset.
            }
        }
        sharedModel = context.snapshotModel(new Matrix4f());
        var inverse = new Matrix4f(projection).mul(view).invert();
        var scratch = new Matrix4f(inverse).translate(0, 0, 0.7f);
        context.draw(quad, blue, scratch, BlendMode.ALPHA, true); // Behind the old mod's quad.
        var front = context.snapshotModel(scratch.set(inverse).translate(0, 0, -0.4f));
        context.draw(quad, blue, front, BlendMode.ALPHA, true);
        scratch.zero();
        var interrupted = new IllegalStateException("raw callback interrupted");
        try {
            context.externalGl(() -> {
                expectCenter(worldTarget, 64, 0, 128, 0.6f);
                dirtyGl();
                throw interrupted;
            });
            throw new AssertionError("raw callback failure was lost");
        } catch (IllegalStateException failure) {
            if (failure != interrupted) throw failure;
        }
        context.draw(quad, blue, front, BlendMode.ALPHA, true);
        var subViewport = new PassTarget(shadow.frameBufferId, 3, 5, 16, 12);
        GL45C.glClearNamedFramebufferfv(shadow.frameBufferId, GL_COLOR, 0, new float[]{0, 0, 0, 1});
        GL45C.glClearNamedFramebufferfv(shadow.frameBufferId, GL_DEPTH, 0, new float[]{1});
        RenderStage.SHADOW.render(new RenderView(new Matrix4f().scaling(0.5f), new Matrix4f()), subViewport);
        expectCenter(subViewport, 0, 0, 255, 0.5f);
        expectPixel(subViewport, subViewport.x(), subViewport.y(), 0, 0, 0, 1f);
        expectCenter(worldTarget, 32, 0, 192, 0.6f);
        require(PassTarget.current().equals(worldTarget), "nested pass leaked target or viewport");
        checkFailedDrain(context);
    }

    private void checkFailedDrain(RenderContext context) {
        var buffers = Minecraft.getInstance().renderBuffers().bufferSource();
        var applied = new Matrix4f(RenderSystem.getModelViewMatrix());
        var stack = RenderSystem.getModelViewStack();
        stack.pushMatrix().translate(1f, 2f, 3f);
        var unapplied = new Matrix4f(stack);
        var sorting = RenderSystem.getVertexSorting();
        int depthFunc = glGetInteger(GL_DEPTH_FUNC);
        int readFramebuffer = glGetInteger(GL_READ_FRAMEBUFFER_BINDING);
        int activeTexture = glGetInteger(GL_ACTIVE_TEXTURE);
        var interrupted = new IllegalStateException("batch interrupted");
        int[] drains = {0};
        buffers.getBuffer(RenderType.debugQuads());
        try {
            Blaze3dRenderStage.handoff(RenderStage.AFTER_PARTICLES, context.view(), buffers, () -> {
                require(PassTarget.current().equals(worldTarget) && glGetInteger(GL_READ_FRAMEBUFFER_BINDING) == readFramebuffer
                        && glGetInteger(GL_ACTIVE_TEXTURE) == activeTexture, "batch resumed with the wrong bindings");
                buffers.endBatch();
                dirtyGl();
                glActiveTexture(activeTexture == GL_TEXTURE7 ? GL_TEXTURE6 : GL_TEXTURE7);
                stack.identity();
                RenderSystem.applyModelViewMatrix();
                if (++drains[0] == 2) throw interrupted;
            }, () -> {
                require(drains[0] == 1 && PassTarget.current().equals(worldTarget)
                        && unapplied.equals(stack) && applied.equals(RenderSystem.getModelViewMatrix()),
                        "earlier batches leaked state into the legacy callback");
                buffers.getBuffer(RenderType.debugQuads());
                stack.identity();
                RenderSystem.applyModelViewMatrix();
                RenderSystem.setProjectionMatrix(new Matrix4f(), VertexSorting.ORTHOGRAPHIC_Z);
                dirtyGl();
                glActiveTexture(activeTexture == GL_TEXTURE7 ? GL_TEXTURE6 : GL_TEXTURE7);
                return null;
            });
            throw new AssertionError("batch failure was lost");
        } catch (IllegalStateException failure) {
            if (failure != interrupted) throw failure;
            require(unapplied.equals(stack) && applied.equals(RenderSystem.getModelViewMatrix())
                    && projection.equals(RenderSystem.getProjectionMatrix()) && RenderSystem.getVertexSorting() == sorting,
                    "failed drain leaked applied or unapplied matrices");
            require(PassTarget.current().equals(worldTarget) && glGetInteger(GL_DEPTH_FUNC) == depthFunc
                    && glGetInteger(GL_READ_FRAMEBUFFER_BINDING) == readFramebuffer && glGetInteger(GL_ACTIVE_TEXTURE) == activeTexture,
                    "failed drain leaked GL state");
        } finally {
            stack.popMatrix();
        }
    }

    private void hud(RenderContext context) {
        if (legacyEvent == null) return;
        var game = Minecraft.getInstance();
        var ortho = context.view().projection(new Matrix4f());
        require(context.view() != sharedView && ortho.m23() == 0f && ortho.m33() == 1f
                && ortho.equals(RenderSystem.getProjectionMatrix()), "HUD did not acquire its orthographic view");
        require(context.target().framebuffer() == game.getMainRenderTarget().frameBufferId, "wrong HUD target");
        // An earlier world-stage model is still usable in the separate HUD callback of the same frame.
        context.draw(quad, blue, sharedModel, BlendMode.OPAQUE, false);
        var model = new Matrix4f().translation(24, 24, 0).scale(6);
        context.draw(quad, blue, model, BlendMode.OPAQUE, false);
        context.flush();
        double scale = game.getWindow().getGuiScale();
        var target = context.target();
        expectPixel(target, target.x() + (int) (24 * scale), target.y() + target.height() - (int) (24 * scale),
                0, 0, 255, -1);
        require(glGetError() == GL_NO_ERROR, "GL error after handoff");
        LogUtils.getLogger().info("Stage check passed for {} with world FBO {} and HUD FBO {}",
                game.options.graphicsMode().get(), worldTarget.framebuffer(), target.framebuffer());
        modesChecked++;
        legacyEvent = null;
    }

    private void createResources() {
        quad = Mesh.builder().vertices(new float[]{-1, -1, 0, 1, -1, 0, 1, 1, 0, -1, 1, 0}, 3 * Float.BYTES,
                VertexAttribute.builder().index(0).size(3).build()).indices(new int[]{0, 1, 2, 2, 3, 0}).build();
        blue = ShaderProgram.fromSources("""
                #version 460 core
                layout(location=0) in vec3 Position;
                uniform mat4 ProjMat, ViewMat, ModelMat;
                void main() { gl_Position = ProjMat * ViewMat * ModelMat * vec4(Position, 1); }
                """, """
                #version 460 core
                out vec4 color;
                void main() { color = vec4(0, 0, 1, 0.5); }
                """);
        shadow = new TextureTarget(32, 32, true, Minecraft.ON_OSX);
    }

    private static void dirtyGl() {
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
        glViewport(2, 3, 7, 9);
        glEnable(GL_SCISSOR_TEST);
        glScissor(0, 0, 1, 1);
        glColorMask(false, false, false, false);
        glDepthMask(false);
        glDepthFunc(GL_NEVER);
    }

    private static int attachment(int attachment) {
        return glGetFramebufferAttachmentParameteri(GL_DRAW_FRAMEBUFFER, attachment, GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME);
    }

    private static void expectCenter(PassTarget target, int red, int green, int blue, float depth) {
        expectPixel(target, target.x() + target.width() / 2, target.y() + target.height() / 2, red, green, blue, depth);
    }

    private static void expectPixel(PassTarget target, int x, int y, int red, int green, int blue, float depth) {
        int previous = glGetInteger(GL_READ_FRAMEBUFFER_BINDING);
        try (var stack = MemoryStack.stackPush()) {
            glBindFramebuffer(GL_READ_FRAMEBUFFER, target.framebuffer());
            var pixel = stack.malloc(4);
            glReadPixels(x, y, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, pixel);
            int r = Byte.toUnsignedInt(pixel.get(0)), g = Byte.toUnsignedInt(pixel.get(1)), b = Byte.toUnsignedInt(pixel.get(2));
            var value = stack.mallocFloat(1);
            glReadPixels(x, y, 1, 1, GL_DEPTH_COMPONENT, GL_FLOAT, value);
            require(Math.abs(r - red) <= 1 && Math.abs(g - green) <= 1 && Math.abs(b - blue) <= 1
                            && (depth < 0 || Math.abs(depth - value.get(0)) < 0.0001f),
                    "FBO " + target.framebuffer() + " pixel " + x + "," + y + " expected RGB "
                            + red + "," + green + "," + blue + " depth " + depth + " got " + r + "," + g + "," + b
                            + " depth " + value.get(0));
        } finally {
            glBindFramebuffer(GL_READ_FRAMEBUFFER, previous);
        }
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
