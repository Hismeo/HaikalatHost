package com.haikalat.host.renderer.resource.mesh;

import com.haikalat.host.renderer.api.input.RenderOptions;
import com.haikalat.host.renderer.diagnostics.Counters;
import com.kaleblangley.haikalat.backend.buffer.GlBuffer;
import org.lwjgl.system.MemoryUtil;
import java.nio.IntBuffer;
import static org.lwjgl.opengl.GL46C.*;

/** CPU staging shared across calls. A view may use a coherent slot or independent orphaned stores. */
public final class StreamBuffer implements AutoCloseable {
    private final GlBuffer vertices = GlBuffer.dynamicVertexBuffer();
    private final TranslucentIndices translucent = new TranslucentIndices();
    private final QuadIndices indices = new QuadIndices();
    private final int vao = VertexFormat.array(vertices.id(), indices.id());
    private final GlBuffer ordered = GlBuffer.elementArrayBuffer(GL_STREAM_DRAW);
    private final int orderedVao = VertexFormat.array(vertices.id(), ordered.id());
    private IntBuffer order = MemoryUtil.memAllocInt(4096);
    private final PackedData owned;
    private PackedData source;
    private int indexBase;
    private MappedStream mapped;
    private boolean mappedBindings;

    /** Static sky meshes own their bytes. Dynamic meshes borrow one published frame page. */
    public StreamBuffer() { this(false); }

    private StreamBuffer(boolean dynamic) { owned = dynamic ? null : new PackedData(VertexFormat.BYTES, 2048); source = owned; }
    public static StreamBuffer dynamic() { return new StreamBuffer(true); }

    public void using(GeometryBuffer geometry) { source = geometry.vertices(); }

    public void begin(Counters counters, RenderOptions.Stream mode) {
        if (mode == RenderOptions.Stream.ORPHAN) return;
        if (mapped == null) mapped = new MappedStream(counters,mode == RenderOptions.Stream.DOUBLE_TAIL);
        mapped.begin();
    }

    public void end() { if (mapped != null) mapped.end(); }
    public int indexBase() { return indexBase; }
    MappedStream mapping() { return mapped; }

    int quadElements() {
        indices.ensure(1);
        return indices.id();
    }

    public int vao() { return vao; }
    public int orderedVao() { return orderedVao; }
    public int indexCount() { return order.position(); }

    /** Assemble only indices for non-contiguous quads. Vertex data stays in its original range. */
    public void include(int first, int length) {
        QuadIndices.write(orderFor(first,length),first,length / 4 * 6);
    }

    public void includeSorted(int first, int length) {
        translucent.append(source.data(),orderFor(first,length),first,length);
    }

    private IntBuffer orderFor(int first, int length) {
        if ((length & 3) != 0 || length < 0 || first < 0 || first > size() - length) {
            throw new IllegalArgumentException("Invalid quad range");
        }
        int count = Math.multiplyExact(length / 4, 6);
        if (order.remaining() < count) {
            order = MemoryUtil.memRealloc(order, Math.max(order.capacity() * 2, order.position() + count));
        }
        return order;
    }
    public int size() { return source.size(); }

    public void vertex(float x, float y, float z, int rgba, float u, float v, int light) {
        source.vertex(x, y, z, rgba, u, v, light);
    }

    public void upload() {
        int count = size();
        if (count == 0) return;
        indices.ensure(count / 4);
        long offset = mapped == null ? -1 : mapped.upload(source.address(), source.length(), order);
        if (offset >= 0) {
            bind(mapped.id(), mapped.id(), offset);
            indexBase = Math.toIntExact((offset + source.length()) / Integer.BYTES);
            mappedBindings = true;
        } else {
            if (mappedBindings) bind(vertices.id(), ordered.id(), 0);
            mappedBindings = false;
            indexBase = 0;
            vertices.upload(source.upload());
            if (order.position() > 0) ordered.upload(order.flip());
        }
    }

    private void bind(int vertexBuffer, int indexBuffer, long offset) {
        glVertexArrayVertexBuffer(vao, 0, vertexBuffer, offset, VertexFormat.BYTES);
        glVertexArrayVertexBuffer(orderedVao, 0, vertexBuffer, offset, VertexFormat.BYTES);
        glVertexArrayElementBuffer(orderedVao, indexBuffer);
    }

    public void clear() {
        if (owned != null) owned.clear();
        order.clear();
    }

    @Override public void close() {
        glDeleteVertexArrays(vao);
        glDeleteVertexArrays(orderedVao);
        ordered.close();
        MemoryUtil.memFree(order);
        vertices.close();
        indices.close();
        if (owned != null) owned.close();
        if (mapped != null) mapped.close();
    }
}
