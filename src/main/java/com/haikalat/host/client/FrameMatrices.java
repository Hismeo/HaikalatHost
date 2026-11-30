package com.haikalat.host.client;

import com.mojang.blaze3d.systems.RenderSystem;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;

import java.util.Arrays;

/** CPU model data for one game frame and all of its nested passes. Only the render thread enters this scope. */
final class FrameMatrices implements AutoCloseable {
    private static final FrameMatrices STORAGE = new FrameMatrices();
    private float[] values = new float[0];
    private int used;
    private int scopes;
    private long generation;

    private FrameMatrices() {}

    static FrameMatrices enter() {
        RenderSystem.assertOnRenderThread();
        STORAGE.scopes++;
        return STORAGE;
    }

    long generation() { return generation; }

    int store(Matrix4fc matrix) {
        int offset = used;
        if (offset == values.length) values = Arrays.copyOf(values, Math.max(64, offset * 2));
        matrix.get(values, offset);
        used += 16;
        return offset;
    }

    Matrix4f read(int offset, Matrix4f destination) {
        return destination.set(values, offset);
    }

    @Override
    public void close() {
        if (--scopes == 0) {
            used = 0;
            generation++;
        }
    }
}
