package com.haikalat.host.renderer.terrain;

import com.kaleblangley.haikalat.backend.buffer.GlBuffer;
import com.kaleblangley.haikalat.core.command.CommandBuffer;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormatElement;

import java.util.ArrayList;

import static org.lwjgl.opengl.GL45C.*;

/** Private VAOs for one layer. Dedicated buffers are bound only during playback. */
final class TerrainVertexArrays implements AutoCloseable {
    private final TerrainArena arena;
    private final GlBuffer offsets;
    private final int elements;
    private final int[] arrays;
    private final ArrayList<Binding> borrowed = new ArrayList<>();
    private int scratch, used;
    private long completed;

    TerrainVertexArrays(TerrainArena arena, GlBuffer offsets, int elements, int blocks) {
        this.arena = arena;
        this.offsets = offsets;
        this.elements = elements;
        arrays = new int[blocks];
    }

    int array(int block) {
        if (arrays[block] == 0) {
            arrays[block] = glCreateVertexArrays();
            configureArray(arrays[block], arena.bufferId(block), elements, offsets);
        }
        return arrays[block];
    }

    /**
     * Inputs above the arena block range refer to already uploaded, validated VBOs.
     * A distinct key keeps each draw in its original position in BlockRuns.
     */
    int borrow(TerrainGeometry geometry) {
        // Only a completed, unexposed, dedicated upload can supply these names. Water must
        // take both buffers from the same VBO so its original sorted indices remain local.
        if (geometry.source() <= 0 || geometry.sorted() && geometry.indexSource() <= 0) return -1;
        if (scratch == 0) {
            scratch = glCreateVertexArrays();
            configureArray(scratch, 0, elements, offsets);
        }
        if (used == 0) completed = arena.completedThrough();
        if (used == borrowed.size()) borrowed.add(new Binding());
        var binding = borrowed.get(used);
        binding.geometry = geometry;
        binding.revision = geometry.revision();
        binding.indexRevision = geometry.indexRevision();
        return arrays.length + used++;
    }

    /** Reuse the layout only while no retired range has become available. A re-upload,
     * re-sort, exposure or close invalidates the old draw even if its GL name was recycled. */
    boolean current() {
        if (used == 0) return true;
        if (completed != arena.completedThrough()) return false;
        for (int i = 0; i < used; i++) if (!borrowed.get(i).current()) return false;
        return true;
    }

    void bind(CommandBuffer commands, int input) {
        if (input < arrays.length) {
            commands.bindVertexArray(array(input));
        } else {
            // Rebind at playback, not while recording: all borrowed draws share one VAO.
            commands.custom(borrowed.get(input - arrays.length)).bindVertexArray(scratch);
        }
    }

    private final class Binding implements Runnable {
        TerrainGeometry geometry;
        long revision, indexRevision;

        boolean current() {
            return geometry.revision() == revision && geometry.indexRevision() == indexRevision
                    && geometry.source() > 0 && (!geometry.sorted() || geometry.indexSource() > 0);
        }

        @Override public void run() {
            glVertexArrayVertexBuffer(scratch, 0, geometry.source(), 0, TerrainGeometry.STRIDE);
            if (geometry.sorted()) glVertexArrayElementBuffer(scratch, geometry.indexSource());
        }
    }

    int borrowedCount() { return used; }

    /** Also safe on an abandoned recording after a GL context change. */
    void discardBorrowed() {
        while (used > 0) borrowed.get(--used).geometry = null;
    }

    void releaseBorrowed() {
        if (used == 0) return;
        // A VAO reference would otherwise pin a buffer deleted by Minecraft after this pass.
        glVertexArrayVertexBuffer(scratch, 0, 0, 0, TerrainGeometry.STRIDE);
        if (borrowed.getFirst().geometry.sorted()) glVertexArrayElementBuffer(scratch, elements);
    }

    private static void configureArray(int vao, int vertices, int elementBuffer, GlBuffer offsets) {
        if (vao == 0) throw new IllegalStateException("Cannot allocate terrain VAO");
        glVertexArrayVertexBuffer(vao, 0, vertices, 0, TerrainGeometry.STRIDE);
        glVertexArrayElementBuffer(vao, elementBuffer);
        var format = DefaultVertexFormat.BLOCK;
        glVertexArrayAttribFormat(vao, 0, 3, GL_FLOAT, false, format.getOffset(VertexFormatElement.POSITION));
        glVertexArrayAttribFormat(vao, 1, 4, GL_UNSIGNED_BYTE, true, format.getOffset(VertexFormatElement.COLOR));
        glVertexArrayAttribFormat(vao, 2, 2, GL_FLOAT, false, format.getOffset(VertexFormatElement.UV0));
        glVertexArrayAttribIFormat(vao, 3, 2, GL_SHORT, format.getOffset(VertexFormatElement.UV2));
        for (int i = 0; i < 4; i++) {
            glEnableVertexArrayAttrib(vao, i);
            glVertexArrayAttribBinding(vao, i, 0);
        }
        if (offsets != null) {
            // The offset stream and divisor live in this private VAO. Stock VAOs and SSBO slots stay untouched.
            int attribute = TerrainShader.OFFSET_ATTRIBUTE;
            glVertexArrayVertexBuffer(vao, 1, offsets.id(), 0L, SolidDrawBatch.OFFSET_BYTES);
            glVertexArrayAttribFormat(vao, attribute, 3, GL_FLOAT, false, 0);
            glVertexArrayAttribBinding(vao, attribute, 1);
            glVertexArrayBindingDivisor(vao, 1, 1);
            glEnableVertexArrayAttrib(vao, attribute);
        }
    }

    @Override public void close() {
        discardBorrowed();
        for (int vao : arrays) if (vao != 0) glDeleteVertexArrays(vao);
        if (scratch != 0) glDeleteVertexArrays(scratch);
    }
}
