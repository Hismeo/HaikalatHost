package com.haikalat.host.renderer.frame;

import com.haikalat.host.renderer.api.frame.FrameDrawer;
import com.kaleblangley.haikalat.backend.buffer.GlBuffer;

import static org.lwjgl.opengl.GL46C.*;

/** One client-owned immutable quad. The platform binds the current resource pack's shader. */
final class ScreenQuad implements FrameDrawer.Quad, AutoCloseable {
    private GlBuffer vertices;
    private int vao;

    private void upload() {
        vertices = GlBuffer.staticVertexBuffer();
        try {
            vertices.upload(new float[]{
                    0, 0, 0,
                    1, 0, 0,
                    1, 1, 0,
                    0, 1, 0
            });
            vao = glCreateVertexArrays();
            glVertexArrayVertexBuffer(vao, 0, vertices.id(), 0, 3 * Float.BYTES);
            glEnableVertexArrayAttrib(vao, 0);
            glVertexArrayAttribFormat(vao, 0, 3, GL_FLOAT, false, 0);
            glVertexArrayAttribBinding(vao, 0, 0);
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    @Override public void draw() {
        if (vao == 0) upload();
        glBindVertexArray(vao);
        try {
            glDrawArrays(GL_TRIANGLE_FAN, 0, 4);
        } finally {
            glBindVertexArray(0);
        }
    }

    @Override public void close() {
        if (vao != 0) glDeleteVertexArrays(vao);
        vao = 0;
        if (vertices != null) vertices.close();
        vertices = null;
    }
}
