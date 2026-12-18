package com.haikalat.host.renderer.resource.mesh;

import com.haikalat.host.renderer.diagnostics.Counters;
import com.kaleblangley.haikalat.backend.buffer.GlBuffer;
import com.kaleblangley.haikalat.backend.sync.GpuFence;
import com.kaleblangley.haikalat.gpu.sync.SlotCompletionTracker;
import org.lwjgl.system.MemoryUtil;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;

/** The mapping is write-only. CPU-side sorting never reads back in-flight GPU memory. */
final class MappedStream implements AutoCloseable {
    private static final int BYTES_PER_SLOT = 4 * 1024 * 1024;
    private final FrameSlots<GpuFence> slots;
    private final GlBuffer buffer;
    private final ByteBuffer mapping;
    private boolean closed;

    MappedStream(Counters counts, boolean lookahead) {
        var tracker = new SlotCompletionTracker<>(lookahead ? 3 : 2,GpuFence::insert,
                (fence, timeout) -> timeout == 0 ? fence.isSignaled() : fence.waitFor(timeout), GpuFence::close);
        slots = new FrameSlots<>(BYTES_PER_SLOT,tracker,counts.stream,counts.trace,lookahead);
        buffer = GlBuffer.dynamicVertexBuffer();
        try {
            buffer.allocatePersistentCoherentWrite(slots.capacity());
            mapping = buffer.mapPersistentCoherentWrite();
            if (mapping == null) throw new IllegalStateException("No coherent vertex mapping");
        } catch (RuntimeException | Error e) {
            buffer.close();
            throw e;
        }
    }

    void begin() { slots.begin(); }
    void end() { slots.end(); }
    int id() { return buffer.id(); }
    GlBuffer buffer() { return buffer; }

    long upload(long vertices, int vertexBytes, IntBuffer order) {
        int indexBytes = Math.multiplyExact(order.position(), Integer.BYTES);
        return upload(vertices,vertexBytes,MemoryUtil.memAddress(order,0),indexBytes);
    }

    long upload(long vertices, int vertexBytes, long indexAddress, int indexBytes) {
        long offset = slots.allocate(Math.addExact(vertexBytes, indexBytes));
        if (offset < 0) return offset;
        long destination = MemoryUtil.memAddress(mapping) + offset;
        MemoryUtil.memCopy(vertices, destination, vertexBytes);
        if (indexBytes != 0) MemoryUtil.memCopy(indexAddress, destination + vertexBytes, indexBytes);
        return offset;
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        try {
            slots.close();
            buffer.unmap();
        } finally {
            buffer.close();
        }
    }
}
