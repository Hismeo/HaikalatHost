package com.haikalat.host.renderer.resource.mesh;

import com.kaleblangley.haikalat.backend.buffer.GlBuffer;
import org.lwjgl.system.MemoryUtil;
import java.nio.IntBuffer;

/** Every quad draw starts at its own base vertex. One sequential index buffer serves all such draws. */
public final class QuadIndices implements AutoCloseable {
    private final GlBuffer buffer = GlBuffer.staticIndexBuffer();
    private int capacity;

    public int id() { return buffer.id(); }
    public int bytes() { return capacity * 6 * Integer.BYTES; }

    public void ensure(int quads) {
        if (quads <= capacity) return;
        int next = Math.max(quads, Math.max(1024, capacity * 2));
        IntBuffer data = MemoryUtil.memAllocInt(Math.multiplyExact(next, 6));
        try {
            write(data,0,next*6);
            buffer.upload(data.flip());
            capacity = next;
        } finally {
            MemoryUtil.memFree(data);
        }
    }

    /** Native order, with one bounds check for the complete contiguous run. */
    static void write(IntBuffer data, int first, int indices) {
        if (!data.isDirect() || data.isReadOnly() || data.order()!=java.nio.ByteOrder.nativeOrder()
                || indices<0 || indices%6!=0 || indices>data.remaining()) throw new IllegalArgumentException("Bad quad run");
        long address=MemoryUtil.memAddress(data);
        for (int i=0, v=first; i<indices; i+=6, v+=4, address+=24) {
            MemoryUtil.memPutInt(address,v);
            MemoryUtil.memPutInt(address+4,v+1);
            MemoryUtil.memPutInt(address+8,v+2);
            MemoryUtil.memPutInt(address+12,v+2);
            MemoryUtil.memPutInt(address+16,v+3);
            MemoryUtil.memPutInt(address+20,v);
        }
        data.position(data.position()+indices);
    }

    @Override public void close() { buffer.close(); }
}
