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
    static final int FIRST_STORAGE_BINDING = TerrainShader.OFFSET_BINDING + 1;
    private static final float BOUNDS_PADDING = 1f / 32f;

    private final GpuIndexedDrawCuller culler;
    private final GlBuffer bounds;
    private final ByteBuffer encoded;
    private final Matrix4f view = new Matrix4f();
    private final Matrix4f projection = new Matrix4f();
    private final Matrix4f viewProjection = new Matrix4f();
    private boolean valid;

    SolidFrustumCulling(int capacity) {
        var stagedBounds = new GlBuffer(GL_SHADER_STORAGE_BUFFER, GL_STREAM_DRAW);
        ByteBuffer staging = null;
        try {
            staging = MemoryUtil.memAlloc(Math.multiplyExact(capacity, GpuIndexedDrawCuller.BOUNDS_BYTES));
            culler = new GpuIndexedDrawCuller(FIRST_STORAGE_BINDING);
        } catch (RuntimeException | Error failure) {
            if (staging != null) MemoryUtil.memFree(staging);
            stagedBounds.close();
            throw failure;
        }
        bounds = stagedBounds;
        encoded = staging;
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

    boolean prepare() {
        // Depth clamp changes the rasterizer's near/far visibility. Leave that run to normal MDI.
        if (!valid || glIsEnabled(GL_DEPTH_CLAMP) || glGetInteger(GL_CLIP_DEPTH_MODE) != GL_NEGATIVE_ONE_TO_ONE) {
            return false;
        }
        projection.mul(view, viewProjection);
        if (!viewProjection.isFinite()) return false;
        bounds.upload(encoded.flip());
        return true;
    }

    void record(CommandBuffer commands, GpuIndexedDrawCuller.Draws draws) {
        culler.recordCull(commands, bounds, 0L, draws, viewProjection, GpuIndexedDrawCuller.ClipDepth.NEGATIVE_ONE_TO_ONE);
    }

    @Override
    public void close() {
        try {
            culler.close();
        } finally {
            bounds.close();
            MemoryUtil.memFree(encoded);
        }
    }
}
