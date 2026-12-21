package com.haikalat.host.renderer.terrain.upload;

import com.haikalat.host.renderer.api.asset.Layer;
import com.haikalat.host.renderer.resource.mesh.QuadIndices;
import com.haikalat.host.renderer.resource.mesh.VertexFormat;
import com.kaleblangley.haikalat.backend.buffer.GlBuffer;
import com.kaleblangley.haikalat.gpu.memory.BufferArena;
import static org.lwjgl.opengl.GL46C.*;

/** Allocations are in whole quads. Optional compute output lives as long as the vertex page. */
public final class TerrainPage implements AutoCloseable {
    final BufferArena space, indexSpace;
    final GlBuffer vertices;
    final GlBuffer indices;
    final int elementBuffer;
    private final boolean compact;
    private final int stride;
    private final int[] arrays = new int[Layer.COUNT*2];
    private FaceStorage faces;
    int liveQuads, liveIndexQuads;
    // Allocations can only shrink the largest gap. A failed first-fit search
    // excludes every equal or larger request until the next release.
    int vertexMiss=Integer.MAX_VALUE, indexMiss=Integer.MAX_VALUE;
    private int groupHint;

    public int groupHint() { return groupHint; }
    public void groupHint(int index) { groupHint = index; }

    TerrainPage(int quads, QuadIndices shared, boolean compact) {
        this.compact = compact;
        stride = compact ? VertexFormat.COMPACT_BYTES : VertexFormat.BYTES;
        space = new BufferArena(quads);
        indexSpace = shared == null ? new BufferArena(quads) : null;
        vertices = GlBuffer.staticVertexBuffer();
        indices = shared == null ? GlBuffer.staticIndexBuffer() : null;
        try {
            vertices.allocateDynamicStorage((long)quads * 4 * stride);
            if (indices != null) indices.allocateDynamicStorage((long)quads * 6 * Integer.BYTES);
            elementBuffer = indices != null ? indices.id() : shared.id();
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    public GlBuffer positionBuffer() { return vertices; }

    public record FaceStorage(GlBuffer vertices, GlBuffer indices, int metadataStart, int vertexWords,
                              int directionStart) {}

    /** A range of at least 64 quads owns one unique cache record at floor(firstQuad / 64). */
    public FaceStorage faceStorage() {
        if (faces != null) return faces;
        long capacity = vertices.sizeBytes() / (4 * stride);
        long metadataStart = capacity * 3; // Six unsigned shorts per quad.
        long cacheBytes = ((capacity + 63) / 64) * 16;
        long header = metadataStart * Integer.BYTES + cacheBytes;
        // Three bit planes per complete 32-quad group. No record is needed
        // for a tail shorter than a subgroup. The generation lives in the header.
        long bytes = header + (capacity/32) * 3 * Integer.BYTES;
        long limit = Math.min(GlBuffer.maxShaderStorageBlockBytes(), Integer.MAX_VALUE);
        if (vertices.sizeBytes() > limit || header > limit) return null;
        int directions = bytes>limit || capacity<64 ? -1 : (int)(header/Integer.BYTES);
        if (directions<0) bytes=header;
        var output = GlBuffer.staticIndexBuffer();
        try {
            output.allocateGpuOnlyStorage(bytes);
            glClearNamedBufferSubData(output.id(), GL_R32UI, metadataStart * Integer.BYTES, cacheBytes,
                    GL_RED_INTEGER, GL_UNSIGNED_INT, (java.nio.ByteBuffer) null);
            return faces = new FaceStorage(vertices,output,(int)metadataStart,stride/Integer.BYTES,directions);
        } catch (RuntimeException | Error failure) {
            output.close();
            throw failure;
        }
    }

    long faceBytes() { return faces == null ? 0 : faces.indices().sizeBytes(); }

    public int array(int layer, int origins, FaceStorage output) {
        int key=output==null ? layer : layer+Layer.COUNT;
        if (arrays[key] != 0) return arrays[key];
        int vao = VertexFormat.array(vertices.id(), output == null ? elementBuffer : output.indices().id(), compact);
        glVertexArrayVertexBuffer(vao, 1, origins, 0, 12);
        glVertexArrayAttribFormat(vao, 4, 3, GL_FLOAT, false, 0);
        glVertexArrayAttribBinding(vao, 4, 1);
        glVertexArrayBindingDivisor(vao, 1, 1);
        glEnableVertexArrayAttrib(vao, 4);
        return arrays[key] = vao;
    }

    @Override public void close() {
        for (int vao : arrays) if (vao != 0) glDeleteVertexArrays(vao);
        vertices.close();
        if (indices != null) indices.close();
        if (faces != null) faces.indices().close();
    }
}
