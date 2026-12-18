package com.haikalat.host.renderer.resource.mesh;

import static org.lwjgl.opengl.GL46C.*;

/** Common shader inputs. Terrain can also supply exact half positions and byte light values. */
public final class VertexFormat {
    public static final int BYTES = 28;
    public static final int COMPACT_BYTES = 20;
    public static final int BRIGHT = 0x00f000f0;

    public static int array(int vertices, int elements) {
        return array(vertices,elements,false);
    }

    public static int array(int vertices, int elements, boolean compact) {
        int vao = glCreateVertexArrays();
        glVertexArrayVertexBuffer(vao, 0, vertices, 0L, compact ? COMPACT_BYTES : BYTES);
        glVertexArrayElementBuffer(vao, elements);
        glVertexArrayAttribFormat(vao, 0, compact ? 4 : 3, compact ? GL_HALF_FLOAT : GL_FLOAT, false, 0);
        glVertexArrayAttribFormat(vao, 1, 4, GL_UNSIGNED_BYTE, true, compact ? 8 : 12);
        glVertexArrayAttribFormat(vao, 2, 2, GL_FLOAT, false, compact ? 12 : 16);
        glVertexArrayAttribIFormat(vao, 3, 2, compact ? GL_UNSIGNED_BYTE : GL_UNSIGNED_SHORT, compact ? 6 : 24);
        for (int i = 0; i < 4; i++) {
            glVertexArrayAttribBinding(vao, i, 0);
            glEnableVertexArrayAttrib(vao, i);
        }
        return vao;
    }

    private VertexFormat() {}
}
