package com.haikalat.check.performance;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexSorting;
import org.joml.Vector3f;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/** HQO1 uses big-endian float keys and unsigned short quad indices. Never retain a game buffer. */
final class QuadCapture {
    private static final int BATCHES = 64;
    private static final int[] QUAD = {0, 1, 2, 2, 3, 0};
    private final Vector3f origin = new Vector3f();
    private Object owner;
    private ByteBuffer trace;
    private int size, batches;

    void observe(Object source, MeshData mesh, MeshData.SortState sorted, VertexSorting sorting) {
        if (!RenderSystem.isOnRenderThread() || batches == BATCHES
                || sorting != VertexSorting.DISTANCE_TO_ORIGIN && sorting != VertexSorting.ORTHOGRAPHIC_Z) return;
        var centers = sorted.centroids();
        if (centers.length < 1024 || centers.length > 16_384) return;
        if (owner == null) {
            owner = source;
            size = centers.length;
            trace = ByteBuffer.allocate(8 + BATCHES * size * (Float.BYTES + Short.BYTES));
            trace.putInt(0x48514F31).putInt(size);
        }
        if (source != owner || centers.length != size) return;
        for (Vector3f center : centers) {
            trace.putFloat(sorting == VertexSorting.ORTHOGRAPHIC_Z ? -center.z() : origin.distanceSquared(center));
        }
        int stride = sorted.indexType().bytes;
        var indices = mesh.indexBuffer();
        if (indices == null || indices.remaining() != QUAD.length * size * stride) {
            throw new IllegalStateException("Incomplete immediate index buffer");
        }
        int p = indices.position();
        for (int i = 0; i < size; i++) {
            int base = 0;
            for (int j = 0; j < QUAD.length; j++, p += stride) {
                int vertex = stride == 2 ? Short.toUnsignedInt(indices.getShort(p)) : indices.getInt(p);
                if (j == 0) base = vertex;
                if (base < 0 || base >= 4 * size || (base & 3) != 0 || vertex != base + QUAD[j]) {
                    throw new IllegalStateException("Invalid quad triangle sequence");
                }
            }
            trace.putShort((short) (base / 4));
        }
        batches++;
    }

    void save(Properties info) throws IOException {
        if (batches != BATCHES || trace.hasRemaining()) throw new IllegalStateException("Incomplete order capture: " + batches);
        Files.write(Path.of("quad-order.bin"), trace.array());
        info.setProperty("mixed.captured_batches", Integer.toString(batches));
        info.setProperty("mixed.captured_quads_per_batch", Integer.toString(size));
    }
}
