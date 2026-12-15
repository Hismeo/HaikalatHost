package com.haikalat.host.renderer.terrain;

import com.kaleblangley.haikalat.backend.buffer.GlBuffer;
import com.kaleblangley.haikalat.core.command.CommandBuffer;
import com.kaleblangley.haikalat.render3d.geometry.GpuIndexedDrawCuller;
import org.joml.Matrix4f;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;

import static org.lwjgl.opengl.GL45C.*;

/** Supplies optional camera-relative mesh bounds to Core's fixed-slot indexed culler. */
final class SolidFrustumCulling implements AutoCloseable {
    static final int FIRST_STORAGE_BINDING = 1;
    private static final float BOUNDS_PADDING = 1f / 32f;

    private final GpuIndexedDrawCuller culler;
    private final ByteBuffer encoded;
    private final Matrix4f view = new Matrix4f();
    private final Matrix4f projection = new Matrix4f();
    private final Matrix4f viewProjection = new Matrix4f();
    private boolean valid;

    SolidFrustumCulling(int capacity) {
        encoded = MemoryUtil.memAlloc(Math.multiplyExact(capacity, GpuIndexedDrawCuller.BOUNDS_BYTES));
        try {
            culler = new GpuIndexedDrawCuller(FIRST_STORAGE_BINDING);
        } catch (RuntimeException | Error failure) {
            MemoryUtil.memFree(encoded);
            throw failure;
        }
    }

    enum Dispatch { NONE, CULL, SHOW_ALL }

    /** One bounds buffer per indirect stream. A non-compute draw must never inherit zero instance counts. */
    static final class Layer implements AutoCloseable {
        private GlBuffer bounds;
        private boolean hasBounds, culled;
        private final Matrix4f lastProjectionView = new Matrix4f();

        private void replace(ByteBuffer data) {
            hasBounds = data != null;
            if (hasBounds) {
                if (bounds == null) bounds = new GlBuffer(GL_SHADER_STORAGE_BUFFER, GL_STREAM_DRAW);
                bounds.upload(data);
            }
        }

        Dispatch plan(boolean reuse, boolean canCull, Matrix4f projectionView) {
            if (!canCull) return reuse && culled ? Dispatch.SHOW_ALL : Dispatch.NONE;
            return reuse && culled && lastProjectionView.equals(projectionView) ? Dispatch.NONE : Dispatch.CULL;
        }

        void submitted(boolean reuse, Dispatch dispatch, Matrix4f projectionView) {
            if (dispatch == Dispatch.CULL) {
                lastProjectionView.set(projectionView);
                culled = true;
            } else if (!reuse || dispatch == Dispatch.SHOW_ALL) {
                culled = false;
            }
        }

        @Override public void close() { if (bounds != null) bounds.close(); }
    }

    void begin() {
        encoded.clear();
        valid = true;
    }

    void append(TerrainGeometry.Bounds mesh, float x, float y, float z) {
        if (!valid) return;
        if (mesh == null || !Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)) {
            valid = false;
            return;
        }
        encoded.putFloat(lower(mesh.minX() + x)).putFloat(lower(mesh.minY() + y))
                .putFloat(lower(mesh.minZ() + z)).putFloat(0f);
        encoded.putFloat(upper(mesh.maxX() + x)).putFloat(upper(mesh.maxY() + y))
                .putFloat(upper(mesh.maxZ() + z)).putFloat(0f);
    }

    private static float lower(float value) { return Math.nextDown(value - BOUNDS_PADDING); }
    private static float upper(float value) { return Math.nextUp(value + BOUNDS_PADDING); }

    void modelView(FloatBuffer value) { view.set(value); }
    void projection(FloatBuffer value) { projection.set(value); }

    Dispatch prepare(Layer layer, boolean reuse) {
        if (!reuse) layer.replace(valid ? encoded.flip() : null);
        projection.mul(view, viewProjection);
        boolean supported = layer.hasBounds && viewProjection.isFinite() && !glIsEnabled(GL_DEPTH_CLAMP)
                && glGetInteger(GL_CLIP_DEPTH_MODE) == GL_NEGATIVE_ONE_TO_ONE;
        return layer.plan(reuse, supported, viewProjection);
    }

    void record(CommandBuffer commands, Layer layer, Dispatch dispatch, GpuIndexedDrawCuller.Draws draws) {
        if (dispatch == Dispatch.SHOW_ALL) culler.recordShowAll(commands, draws);
        else culler.recordCull(commands, layer.bounds, 0L, draws, viewProjection, GpuIndexedDrawCuller.ClipDepth.NEGATIVE_ONE_TO_ONE);
    }

    void submitted(Layer layer, boolean reuse, Dispatch dispatch) {
        layer.submitted(reuse, dispatch, viewProjection);
    }

    @Override
    public void close() {
        try {
            culler.close();
        } finally {
            MemoryUtil.memFree(encoded);
        }
    }
}
