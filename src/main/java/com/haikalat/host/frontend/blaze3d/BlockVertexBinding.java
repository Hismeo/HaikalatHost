package com.haikalat.host.frontend.blaze3d;

import com.haikalat.host.renderer.terrain.TerrainGeometry;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexFormatElement;

import static org.lwjgl.opengl.GL45C.*;

/** A view of the original BLOCK VAO. Vanilla owns and deletes both names. */
public final class BlockVertexBinding implements TerrainGeometry.VertexBinding {
    private final int vao, original;
    private boolean privateStorage;

    public BlockVertexBinding(int vao, int original, boolean privateStorage) {
        this.vao = vao;
        this.original = original;
        this.privateStorage = privateStorage;
    }

    public static boolean supported() {
        VertexFormat format = DefaultVertexFormat.BLOCK;
        var elements = format.getElements();
        return format.getVertexSize() == 32 && elements.size() == 5
                && elements.get(0) == VertexFormatElement.POSITION && elements.get(1) == VertexFormatElement.COLOR
                && elements.get(2) == VertexFormatElement.UV0 && elements.get(3) == VertexFormatElement.UV2
                && elements.get(4) == VertexFormatElement.NORMAL;
    }

    @Override
    public void bind(int arenaBuffer, long byteOffset) {
        route(arenaBuffer, byteOffset, 0);
        if (privateStorage) {
            // The same Java object can have been uploaded before the arena was ready.
            glNamedBufferData(original, 0L, GL_STATIC_DRAW);
            privateStorage = false;
        }
    }

    @Override
    public void materialize(int arenaBuffer, long byteOffset, int byteLength) {
        glNamedBufferData(original, byteLength, GL_STATIC_DRAW);
        if (glGetNamedBufferParameteri(original, GL_BUFFER_SIZE) != byteLength)
            throw new IllegalStateException("Cannot materialize terrain vertices");
        glCopyNamedBufferSubData(arenaBuffer, original, byteOffset, 0L, byteLength);
        route(original, 0L, 0);
        privateStorage = true;
    }

    /** Only after the vanilla upload succeeded. A format change has already replaced its active attributes. */
    public void uploadedDedicated(TerrainGeometry geometry, VertexFormat format) {
        privateStorage = true;
        if (geometry.virtual()) {
            // Equal formats skip setupBufferState. Smaller formats leave disabled bindings behind.
            int first = DefaultVertexFormat.BLOCK.equals(format) ? 0 : format.getElements().size();
            route(original, 0L, first);
            geometry.uploadedDedicated();
        }
    }

    private void route(int source, long offset, int first) {
        VertexFormat format = DefaultVertexFormat.BLOCK;
        var elements = format.getElements();
        // glVertexAttribPointer gave each attribute its own binding with relative offset zero.
        for (int i = first; i < elements.size(); i++) {
            glVertexArrayVertexBuffer(vao, i, source, offset + format.getOffset(elements.get(i)), format.getVertexSize());
        }
    }
}
