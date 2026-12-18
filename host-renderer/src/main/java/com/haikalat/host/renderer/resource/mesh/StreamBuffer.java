package com.haikalat.host.renderer.resource.mesh;

import com.haikalat.host.renderer.api.input.RenderOptions;
import com.haikalat.host.renderer.diagnostics.Counters;
import com.kaleblangley.haikalat.backend.buffer.GlBuffer;
import org.lwjgl.system.MemoryUtil;
import java.nio.ByteBuffer;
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
    private ByteBuffer bytes = MemoryUtil.memAlloc(64 * 1024);
    private long address = MemoryUtil.memAddress(bytes);
    private int cursor, indexBase;
    private MappedStream mapped;
    private boolean mappedBindings;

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
        translucent.append(bytes,orderFor(first,length),first,length);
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
    public int size() { return cursor / VertexFormat.BYTES; }

    public void vertex(float x, float y, float z, int rgba, float u, float v, int light) {
        if (bytes.capacity() - cursor < VertexFormat.BYTES) {
            bytes = MemoryUtil.memRealloc(bytes, Math.multiplyExact(bytes.capacity(), 2));
            address = MemoryUtil.memAddress(bytes);
        }
        // The one capacity check covers this complete 28-byte vertex. No view can escape a resize.
        long p = address + cursor;
        MemoryUtil.memPutFloat(p, x);
        MemoryUtil.memPutFloat(p + 4, y);
        MemoryUtil.memPutFloat(p + 8, z);
        MemoryUtil.memPutInt(p + 12, rgba);
        MemoryUtil.memPutFloat(p + 16, u);
        MemoryUtil.memPutFloat(p + 20, v);
        MemoryUtil.memPutInt(p + 24, light);
        cursor += VertexFormat.BYTES;
    }

    public void upload() {
        int count = size();
        if (count == 0) return;
        indices.ensure(count / 4);
        long offset = mapped == null ? -1 : mapped.upload(address, cursor, order);
        if (offset >= 0) {
            bind(mapped.id(), mapped.id(), offset);
            indexBase = Math.toIntExact((offset + cursor) / Integer.BYTES);
            mappedBindings = true;
        } else {
            if (mappedBindings) bind(vertices.id(), ordered.id(), 0);
            mappedBindings = false;
            indexBase = 0;
            vertices.upload(bytes.limit(cursor));
            if (order.position() > 0) ordered.upload(order.flip());
        }
    }

    private void bind(int vertexBuffer, int indexBuffer, long offset) {
        glVertexArrayVertexBuffer(vao, 0, vertexBuffer, offset, VertexFormat.BYTES);
        glVertexArrayVertexBuffer(orderedVao, 0, vertexBuffer, offset, VertexFormat.BYTES);
        glVertexArrayElementBuffer(orderedVao, indexBuffer);
    }

    public void clear() {
        bytes.clear();
        order.clear();
        cursor = 0;
    }

    @Override public void close() {
        glDeleteVertexArrays(vao);
        glDeleteVertexArrays(orderedVao);
        ordered.close();
        MemoryUtil.memFree(order);
        vertices.close();
        indices.close();
        MemoryUtil.memFree(bytes);
        if (mapped != null) mapped.close();
    }
}
