package com.haikalat.host.client;

import com.kaleblangley.haikalat.backend.GlDebug;
import com.kaleblangley.haikalat.backend.shader.ShaderProgram;
import com.kaleblangley.haikalat.backend.state.HostGlState;
import com.kaleblangley.haikalat.core.BlendMode;
import com.kaleblangley.haikalat.core.device.GlRenderDevice;
import com.kaleblangley.haikalat.core.mesh.Mesh;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferUploader;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import static org.lwjgl.opengl.GL11C.*;
import static org.lwjgl.opengl.GL14C.GL_FUNC_ADD;
import static org.lwjgl.opengl.GL30C.*;

/** Records model-space draws in the coordinate system of the current pass. */
public final class RenderContext {
    private static final GlRenderDevice DEVICE = new GlRenderDevice();
    private final RenderView view;
    private final PassTarget target;
    private final FrameMatrices frame;
    private final List<Draw> draws = new ArrayList<>();

    RenderContext(RenderView view, PassTarget target, FrameMatrices frame) {
        this.view = Objects.requireNonNull(view);
        this.target = Objects.requireNonNull(target);
        this.frame = frame;
    }

    public RenderView view() { return view; }
    public PassTarget target() { return target; }

    /** Reusable across passes of this frame. The caller can immediately mutate its matrix. */
    public Model snapshotModel(Matrix4fc matrix) {
        checkRecording();
        return new Model(frame.generation(), frame.store(matrix));
    }

    public void draw(Mesh mesh, ShaderProgram shader, Matrix4fc model, BlendMode blend, boolean depthTest) {
        checkRecording();
        enqueue(mesh, shader, frame.store(model), blend, depthTest);
    }

    /** The shader consumes ProjMat * ViewMat * ModelMat. Mesh and program must live through submission. */
    public void draw(Mesh mesh, ShaderProgram shader, Model model, BlendMode blend, boolean depthTest) {
        checkRecording();
        if (model.generation != frame.generation()) throw new IllegalArgumentException("Model belongs to another frame");
        enqueue(mesh, shader, model.offset, blend, depthTest);
    }

    private void enqueue(Mesh mesh, ShaderProgram shader, int offset, BlendMode blend, boolean depthTest) {
        draws.add(new Draw(Objects.requireNonNull(mesh), Objects.requireNonNull(shader), offset,
                Objects.requireNonNull(blend), depthTest));
    }

    /** Executes earlier draws, then lends the draw FBO and viewport to raw OpenGL on the render thread. */
    public void externalGl(Runnable render) {
        checkRecording();
        Objects.requireNonNull(render);
        flush();
        TerrainDrawBatch.flushPending();
        try (var state = HostGlState.capture()) {
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, target.framebuffer());
            glViewport(target.x(), target.y(), target.width(), target.height());
            invalidateBindings();
            render.run();
        } finally {
            invalidateBindings();
        }
    }

    public void flush() {
        checkRecording();
        if (draws.isEmpty()) return;
        var commands = DEVICE.createCommandBuffer();
        try (var state = HostGlState.capture()) {
            commands.bindFramebuffer(GL_DRAW_FRAMEBUFFER, target.framebuffer())
                    .viewport(target.x(), target.y(), target.width(), target.height())
                    .enableScissor(false).enableCullFace(false).depthFunc(GL_LEQUAL).blendEquation(GL_FUNC_ADD);
            glColorMask(true, true, true, true);
            var matrix = new Matrix4f();
            ShaderProgram bound = null;
            int boundModel = -1;
            for (Draw draw : draws) {
                if (draw.shader != bound) {
                    bound = draw.shader;
                    commands.bindShader(bound);
                    view.bind(commands, bound);
                    boundModel = -1;
                }
                if (draw.modelOffset != boundModel) {
                    boundModel = draw.modelOffset;
                    commands.setUniformMat4(bound, "ModelMat", frame.read(boundModel, matrix));
                }
                commands.materialState(draw.blend, draw.depthTest).bindMesh(draw.mesh).drawMesh(draw.mesh);
            }
            DEVICE.invalidateState();
            DEVICE.execute(commands);
        } finally {
            draws.clear();
            invalidateBindings();
        }
    }

    static void invalidateBindings() {
        BufferUploader.invalidate();
        GlDebug.contextStateChanged();
    }

    private void checkRecording() {
        RenderSystem.assertOnRenderThread();
        if (!RenderStage.isRecording(this)) throw new IllegalStateException("Render pass is outside its callback");
    }

    void discard() {
        draws.clear();
    }

    public static final class Model {
        private final long generation;
        private final int offset;

        private Model(long generation, int offset) {
            this.generation = generation;
            this.offset = offset;
        }
    }

    private record Draw(Mesh mesh, ShaderProgram shader, int modelOffset, BlendMode blend, boolean depthTest) {}
}
