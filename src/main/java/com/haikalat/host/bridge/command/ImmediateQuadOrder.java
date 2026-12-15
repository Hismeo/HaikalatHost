package com.haikalat.host.bridge.command;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexFormatElement;
import com.mojang.blaze3d.vertex.VertexSorting;
import org.joml.Vector3f;

import java.nio.ByteBuffer;
import java.util.Arrays;

/**
 * Scratch owned by one stock BufferSource. Its private endBatch discards the SortState
 * immediately; unlike terrain, it only hands the finished index buffer to RenderType.draw.
 */
public final class ImmediateQuadOrder implements VertexSorting {
    private static final int MAX_QUADS = 16_384;
    // The vanilla writer consumes the complete order array, not an active prefix.
    // Alternate sizes share the vector pool, but must have exact-length array views.
    private record Shape(Vector3f[] centers, int[] order) {}
    private final Shape[] recent = new Shape[8];
    private int size, retained;
    private final Vector3f origin = new Vector3f();
    private final QuadPermutation permutation = new QuadPermutation();
    private Vector3f[] pool = new Vector3f[0];
    private float[] distances;
    private Shape active;
    private VertexSorting original;
    private int count, stride;

    public boolean begin(MeshData.DrawState state, VertexSorting sorting) {
        if (original != null || state.mode() != VertexFormat.Mode.QUADS || (state.vertexCount() & 3) != 0) return false;
        var format = state.format();
        if (format != DefaultVertexFormat.NEW_ENTITY && format != DefaultVertexFormat.BLOCK
                && format != DefaultVertexFormat.POSITION_COLOR && format != DefaultVertexFormat.POSITION_COLOR_TEX_LIGHTMAP
                && format != DefaultVertexFormat.POSITION_TEX_COLOR) return false;
        if (format.getOffset(VertexFormatElement.POSITION) != 0) return false;
        return begin(state.vertexCount() / 4, format.getVertexSize(), sorting);
    }

    boolean begin(int quads, int vertexStride, VertexSorting sorting) {
        if (original != null || quads < 2 || quads > MAX_QUADS
                || (sorting != DISTANCE_TO_ORIGIN && sorting != ORTHOGRAPHIC_Z)) return false;
        original = sorting;
        count = quads;
        stride = vertexStride;
        return true;
    }

    public void end() {
        active = null;
        original = null;
    }

    /** Move repeated entity and overlay sizes to the front; never retain more array
     * elements than two maximum-size batches, even under constantly changing loads. */
    private Shape shape() {
        int index = 0;
        while (index < size && recent[index].order.length != count) index++;
        Shape result;
        if (index < size) {
            result = recent[index];
        } else {
            while (size == recent.length || retained + count > 2 * MAX_QUADS) {
                retained -= recent[--size].order.length;
                recent[size] = null;
            }
            index = size++;
            result = new Shape(Arrays.copyOf(pool, count), new int[count]);
            retained += count;
        }
        if (index > 0) System.arraycopy(recent, 0, recent, 1, index);
        return recent[0] = result;
    }

    /** Same diagonal midpoint and floating-point order as MeshData.unpackQuadCentroids. */
    public Vector3f[] unpack(ByteBuffer vertices, int vertexCount, int vertexStride) {
        if (original == null || vertexCount != count * 4 || vertexStride != stride
                || vertices.remaining() != vertexCount * stride) return null;
        if (pool.length < count) {
            int old = pool.length;
            int capacity = Math.min(MAX_QUADS, Math.max(count, old * 2));
            pool = Arrays.copyOf(pool, capacity);
            for (int i = old; i < capacity; i++) pool[i] = new Vector3f();
            distances = new float[capacity];
        }
        active = shape();
        var centers = active.centers;
        int p = vertices.position();
        for (int i = 0; i < count; i++, p += stride * 4) {
            int q = p + stride * 2;
            centers[i].set((vertices.getFloat(p) + vertices.getFloat(q)) / 2.0F,
                    (vertices.getFloat(p + 4) + vertices.getFloat(q + 4)) / 2.0F,
                    (vertices.getFloat(p + 8) + vertices.getFloat(q + 8)) / 2.0F);
        }
        return centers;
    }

    @Override public int[] sort(Vector3f[] values) {
        if (active == null || values != active.centers) return original.sort(values);
        boolean ortho = original == ORTHOGRAPHIC_Z;
        for (int i = 0; i < count; i++) {
            distances[i] = ortho ? -values[i].z() : origin.distanceSquared(values[i]);
        }
        if (!QuadPermutation.stillOrdered(distances, active.order)) permutation.sort(distances, active.order);
        return active.order;
    }
}
