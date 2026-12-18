package com.haikalat.host.renderer.resource.mesh;

import com.kaleblangley.haikalat.backend.buffer.GlBuffer;
import com.kaleblangley.haikalat.core.command.CommandBuffer;
import com.kaleblangley.haikalat.rendering.geometry.IndexedDraw;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import static org.lwjgl.opengl.GL46C.*;

/** A contiguous set of attributes and indexed draws. Both ranges share a frame slot and
 * fence, or both use orphaned buffers. A base instance always refers to this submission. */
final class InstanceStream implements AutoCloseable {
    private static final int COMMAND_BYTES = 5 * Integer.BYTES;
    private final GlBuffer fallbackData = GlBuffer.dynamicVertexBuffer();
    private final GlBuffer fallbackDraws = new GlBuffer(GL_DRAW_INDIRECT_BUFFER, GL_STREAM_DRAW);
    private final int stride;
    private ByteBuffer data, draws;
    private GlBuffer indirect;
    private long offset;
    private int ordered;

    InstanceStream(int stride, int initialDraws) {
        this.stride = stride;
        data = MemoryUtil.memAlloc(stride * 256);
        draws = MemoryUtil.memAlloc(COMMAND_BYTES * initialDraws);
    }

    ByteBuffer next() {
        if (data.remaining() < stride) data = grow(data);
        return data;
    }

    private static ByteBuffer grow(ByteBuffer buffer) {
        return MemoryUtil.memRealloc(buffer, Math.multiplyExact(buffer.capacity(), 2));
    }

    int instances() { return data.position() / stride; }
    int commands() { return draws.position() / COMMAND_BYTES; }

    void add(int indices, int firstIndex, int vertex, int first, int count) {
        if (first < 0 || count <= 0 || first > instances() - count) throw new IllegalArgumentException("Bad instance span");
        if (draws.remaining() < COMMAND_BYTES) draws = grow(draws);
        draws.putInt(indices).putInt(count).putInt(firstIndex).putInt(vertex).putInt(first);
        ordered += count;
    }

    /** A shared outline attachment can disappear before the final batch is bound.
     * Preserve offsets of later instances without issuing an invalid draw. */
    void omit(int first,int count) {
        if (first<0 || count<0 || first>instances()-count) throw new IllegalArgumentException("Bad omitted span");
        ordered+=count;
    }

    int upload(StreamBuffer stream, int vao, int binding) {
        if (ordered * stride != data.position()) throw new IllegalStateException("Unordered instance data");
        if (draws.position() == 0) return 0;
        int bytes = data.position(), commandBytes = draws.position();
        var mapped = stream.mapping();
        long start = mapped == null ? -1 : mapped.upload(MemoryUtil.memAddress(data, 0), bytes,
                MemoryUtil.memAddress(draws, 0), commandBytes);
        if (start < 0) {
            fallbackData.upload(data.flip());
            fallbackDraws.upload(draws.flip());
            glVertexArrayVertexBuffer(vao, binding, fallbackData.id(), 0, stride);
            indirect = fallbackDraws;
            offset = 0;
        } else {
            glVertexArrayVertexBuffer(vao, binding, mapped.id(), start, stride);
            indirect = mapped.buffer();
            offset = start + bytes;
        }
        return bytes + commandBytes;
    }

    void record(CommandBuffer cmd, int first, int count) {
        cmd.multiDrawIndexedIndirect(IndexedDraw.Topology.TRIANGLES, IndexedDraw.IndexType.UINT32, indirect,
                offset + (long) first * COMMAND_BYTES, count, COMMAND_BYTES);
    }

    void clear() {
        data.clear();
        draws.clear();
        ordered = 0;
    }

    @Override public void close() {
        fallbackData.close();
        fallbackDraws.close();
        MemoryUtil.memFree(data);
        MemoryUtil.memFree(draws);
    }
}
