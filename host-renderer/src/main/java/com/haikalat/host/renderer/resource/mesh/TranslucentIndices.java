package com.haikalat.host.renderer.resource.mesh;

import com.haikalat.host.renderer.scene.QuadPermutation;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import org.joml.Vector3f;

/** Camera-relative positions are already staged. Reorder only the indices, within one material. */
final class TranslucentIndices {
    private final QuadPermutation sorter = new QuadPermutation();
    private final Vector3f center = new Vector3f();
    private float[] distances = new float[128];
    private int[] order = new int[128];

    void append(ByteBuffer bytes, IntBuffer destination, int first, int length) {
        int quads = length / 4;
        if (quads > order.length) {
            int capacity = Math.max(quads,order.length * 2);
            distances = new float[capacity];
            order = new int[capacity];
        }
        for (int i = 0; i < quads; i++) {
            int a = (first + i*4) * VertexFormat.BYTES;
            int c = a + 2 * VertexFormat.BYTES;
            distances[i] = center.set(bytes.getFloat(a),bytes.getFloat(a+4),bytes.getFloat(a+8))
                    .add(bytes.getFloat(c),bytes.getFloat(c+4),bytes.getFloat(c+8))
                    .mul(.5f).lengthSquared();
        }
        sorter.sort(distances,order,quads);
        for (int i = 0; i < quads; i++) {
            int vertex = first + 4 * order[i];
            destination.put(vertex).put(vertex+1).put(vertex+2).put(vertex+2).put(vertex+3).put(vertex);
        }
    }
}
