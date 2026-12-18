package com.haikalat.host.renderer.graph.pipeline;

import com.kaleblangley.haikalat.render3d.geometry.GpuIndexedDrawCuller;
import org.joml.Matrix4f;

/**
 * Visibility lives in a private indirect table. Its instance counts survive a draw.
 * Do not publish a new matrix when the command buffer was only recorded or failed.
 */
public final class CullState implements IndirectWork {
    public enum Operation { REUSE, CULL, SHOW_ALL }

    private final Matrix4f requested = new Matrix4f();
    private final Matrix4f resident = new Matrix4f();
    private boolean known, all;
    private Operation operation;

    public Matrix4f matrix() { return requested; }
    public Operation operation() { return operation; }

    /** A complete CPU upload initializes every instance count to one. */
    public void uploaded() {
        known = all = true;
        operation = null;
    }

    /** Patched rows are visible, but untouched rows may still be hidden. */
    public void patched() {
        known = false;
        operation = null;
    }

    @Override public int prepare(Clip clip) {
        return prepare(clip.standardDepth()) ? GpuIndexedDrawCuller.STORAGE_BINDINGS : 0;
    }

    public boolean prepare(boolean clipSupported) {
        boolean showAll = !clipSupported || !requested.isFinite();
        if (known && all == showAll && (showAll || resident.equals(requested))) {
            operation = Operation.REUSE;
            return false;
        }
        // A failing submission might already have written a prefix of the table.
        known = false;
        operation = showAll ? Operation.SHOW_ALL : Operation.CULL;
        return true;
    }

    @Override public void submitted() {
        if (operation == null) throw new IllegalStateException("Cull state was not prepared");
        if (operation == Operation.REUSE) return;
        known = true;
        all = operation == Operation.SHOW_ALL;
        if (!all) resident.set(requested);
    }
}
