package com.haikalat.host.client;

import com.haikalat.host.mixin.client.BlendModeAccessor;
import com.haikalat.host.mixin.client.BufferSourceAccessor;
import com.haikalat.host.mixin.client.EffectInstanceAccessor;
import com.haikalat.host.mixin.client.HostGlStateAccessor;
import com.haikalat.host.mixin.client.ShaderInstanceAccessor;
import com.kaleblangley.haikalat.backend.state.HostGlState;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexSorting;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.ShaderInstance;
import net.neoforged.neoforge.client.GlStateBackup;
import org.joml.Matrix4f;

import java.util.function.Supplier;

import static org.lwjgl.opengl.GL11C.*;
import static org.lwjgl.opengl.GL13C.*;
import static org.lwjgl.opengl.GL30C.*;

/** Hands a vanilla-owned batch source and its actual attachments over at a known drain point. */
public final class Blaze3dRenderStage {
    private static final boolean REUSE_BINDING_SNAPSHOT = Boolean.parseBoolean(
            System.getProperty("haikalathost.reuseHandoffSnapshot", "true"));
    private Blaze3dRenderStage() {}

    public static <T> T handoff(RenderStage stage, RenderView view, MultiBufferSource.BufferSource buffers,
                                Runnable finishBatches, Supplier<T> legacy) {
        RenderSystem.assertOnRenderThread();
        if (!RenderStage.isAvailable()) return legacy.get();
        var sample = HandoffMetrics.begin(stage);
        boolean completed = false;
        try {
            RenderStage.flushRecording();
            TerrainDrawBatch.flushPending();
            HandoffMetrics.mark(sample, HandoffMetrics.Phase.FLUSH);
            var target = PassTarget.current();
            HandoffMetrics.mark(sample, HandoffMetrics.Phase.TARGET_CAPTURE);
            if (hasBatches(buffers)) {
                // RenderType setup/clear can change shader globals as well as the output FBO.
                // The original event still enters with the state its caller established.
                try (var earlierBatches = new LegacyScope(target)) {
                    HandoffMetrics.mark(sample, HandoffMetrics.Phase.STATE_CAPTURE);
                    finishBatches.run();
                    HandoffMetrics.mark(sample, HandoffMetrics.Phase.PRIOR_DRAIN);
                }
                HandoffMetrics.mark(sample, HandoffMetrics.Phase.STATE_RESTORE);
            }
            T result;
            try (var scope = new LegacyScope(target)) {
                HandoffMetrics.mark(sample, HandoffMetrics.Phase.STATE_CAPTURE);
                result = legacy.get();
                HandoffMetrics.mark(sample, HandoffMetrics.Phase.LEGACY_CALLBACK);
                // A RenderType may have queued pose-transformed vertices. Its shader still reads the
                // applied Blaze3D matrices and vertex sorting when endBatch actually draws them.
                if (hasBatches(buffers)) {
                    scope.resumeBatchState();
                    HandoffMetrics.mark(sample, HandoffMetrics.Phase.BATCH_RESUME);
                    finishBatches.run();
                    HandoffMetrics.mark(sample, HandoffMetrics.Phase.LATE_DRAIN);
                }
            }
            HandoffMetrics.mark(sample, HandoffMetrics.Phase.STATE_RESTORE);
            stage.render(view, target);
            HandoffMetrics.mark(sample, HandoffMetrics.Phase.HOST_STAGE);
            completed = true;
            return result;
        } finally {
            HandoffMetrics.finish(sample, completed);
        }
    }

    private static boolean hasBatches(MultiBufferSource.BufferSource buffers) {
        // A replacement buffer source can maintain additional queues in its own endBatch implementation.
        return buffers.getClass() != MultiBufferSource.BufferSource.class
                || !((BufferSourceAccessor) buffers).haikalathost$startedBuilders().isEmpty();
    }

    private static final class LegacyScope implements AutoCloseable {
        private final PassTarget target;
        private final int readFramebuffer = glGetInteger(GL_READ_FRAMEBUFFER_BINDING);
        private final GlStateBackup pipeline = new GlStateBackup();
        private HostGlState gl = HostGlState.capture();
        private final Matrix4f projection = new Matrix4f(RenderSystem.getProjectionMatrix());
        private final VertexSorting sorting = RenderSystem.getVertexSorting();
        private final Matrix4f stackTop = new Matrix4f(RenderSystem.getModelViewStack());
        private final Matrix4f appliedView = new Matrix4f(RenderSystem.getModelViewMatrix());
        private final Matrix4f textureMatrix = new Matrix4f(RenderSystem.getTextureMatrix());
        private final float[] color = RenderSystem.getShaderColor().clone();
        private final ShaderInstance shader = RenderSystem.getShader();
        private final int[] shaderTextures = new int[12];

        private LegacyScope(PassTarget target) {
            this.target = target;
            RenderSystem.backupGlState(pipeline);
            for (int unit = 0; unit < shaderTextures.length; unit++) {
                shaderTextures[unit] = RenderSystem.getShaderTexture(unit);
            }
        }

        private void bindTarget() {
            glBindFramebuffer(GL_READ_FRAMEBUFFER, readFramebuffer);
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, target.framebuffer());
            GlStateManager._viewport(target.x(), target.y(), target.width(), target.height());
        }

        private void resumeBatchState() {
            // Replay managed changes on top of the stage's bindings. This also handles a legacy
            // listener that used raw GL behind the Blaze3D depth, blend, shader or VAO caches.
            var batchPipeline = new GlStateBackup();
            RenderSystem.backupGlState(batchPipeline);
            restoreBindings();
            // The late drain sees the callback's managed pipeline flags on top of the original
            // bindings. It can run raw GL or throw, so close must still restore the entry state.
            // Core 0.28.2 changes only the one-shot guard when restoring its captured values.
            // At this point the driver has those values again; do not query them all a second time.
            if (REUSE_BINDING_SNAPSHOT) {
                ((HostGlStateAccessor) (Object) gl).haikalathost$setRestored(false);
            } else {
                gl = HostGlState.capture();
            }
            RenderSystem.restoreGlState(batchPipeline);
        }

        private void restoreBindings() {
            RenderSystem.restoreGlState(pipeline);
            if (!gl.isRestored()) {
                gl.restore();
                // Restore the Java texture binding cache to the driver's restored bindings.
                int active = glGetInteger(GL_ACTIVE_TEXTURE);
                GlStateManager._activeTexture(active);
                for (int unit = 0; unit < shaderTextures.length; unit++) {
                    GlStateManager._activeTexture(GL_TEXTURE0 + unit);
                    GlStateManager._bindTexture(glGetInteger(GL_TEXTURE_BINDING_2D));
                }
                GlStateManager._activeTexture(active);
            }
            ShaderInstanceAccessor.haikalathost$setLastProgram(-1);
            EffectInstanceAccessor.haikalathost$setLastProgram(-1);
            BlendModeAccessor.haikalathost$setLastApplied(null);
            bindTarget();
            RenderContext.invalidateBindings();
        }

        @Override
        public void close() {
            try {
                restoreBindings();
            } finally {
                RenderSystem.setProjectionMatrix(projection, sorting);
                // The stack can contain edits that have not been applied to the shader globals yet.
                RenderSystem.getModelViewStack().set(stackTop);
                RenderSystem.getModelViewMatrix().set(appliedView);
                RenderSystem.setTextureMatrix(textureMatrix);
                RenderSystem.setShaderColor(color[0], color[1], color[2], color[3]);
                RenderSystem.setShader(() -> shader);
                for (int unit = 0; unit < shaderTextures.length; unit++) {
                    RenderSystem.setShaderTexture(unit, shaderTextures[unit]);
                }
            }
        }
    }
}
