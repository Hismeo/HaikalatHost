package com.haikalat.host.renderer.resource.mesh;

import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;

/** CPU storage in the final vertex or instance format. Only offsets survive a resize. */
final class PackedData implements AutoCloseable {
    final int stride;
    private ByteBuffer bytes, upload;

    PackedData(int stride, int elements) {
        this.stride = stride;
        bytes = MemoryUtil.memAlloc(stride * elements);
        upload = bytes.asReadOnlyBuffer().order(bytes.order());
    }

    int size() { return bytes.position() / stride; }
    int length() { return bytes.position(); }
    long address() { return MemoryUtil.memAddress(bytes, 0); }
    ByteBuffer data() { return bytes; }
    ByteBuffer upload() { return upload.clear().limit(bytes.position()); }

    ByteBuffer next() {
        if (bytes.remaining() < stride) {
            bytes = MemoryUtil.memRealloc(bytes, Math.multiplyExact(bytes.capacity(), 2));
            upload = bytes.asReadOnlyBuffer().order(bytes.order());
        }
        return bytes;
    }

    void vertex(float x, float y, float z, int rgba, float u, float v, int light) {
        var out = next();
        long p = MemoryUtil.memAddress(out);
        MemoryUtil.memPutFloat(p, x);
        MemoryUtil.memPutFloat(p + 4, y);
        MemoryUtil.memPutFloat(p + 8, z);
        MemoryUtil.memPutInt(p + 12, rgba);
        MemoryUtil.memPutFloat(p + 16, u);
        MemoryUtil.memPutFloat(p + 20, v);
        MemoryUtil.memPutInt(p + 24, light);
        out.position(out.position() + VertexFormat.BYTES);
    }

    void clear() { bytes.clear(); }
    @Override public void close() {
        if (bytes != null) MemoryUtil.memFree(bytes);
        bytes = upload = null;
    }
}
