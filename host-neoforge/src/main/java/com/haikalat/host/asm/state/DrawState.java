package com.haikalat.host.asm.state;

import com.haikalat.host.renderer.api.interop.Target;
import static org.lwjgl.opengl.GL46C.*;

/**
 * Frozen only for the lifetime of an adjacent run of glDrawArrays. Any other operation or
 * listener outside the proof terminates the run before it can mutate storage or raster state.
 */
public record DrawState(int fbo, int program, int vao, int textureUnit, int texture2d,
                        boolean depth, boolean depthWrite, int depthFunction,
                        boolean blend, int source, int destination, int sourceAlpha, int destinationAlpha) {
    public static DrawState capture() {
        return new DrawState(glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING), glGetInteger(GL_CURRENT_PROGRAM),
                glGetInteger(GL_VERTEX_ARRAY_BINDING), glGetInteger(GL_ACTIVE_TEXTURE), glGetInteger(GL_TEXTURE_BINDING_2D),
                glIsEnabled(GL_DEPTH_TEST), glGetBoolean(GL_DEPTH_WRITEMASK), glGetInteger(GL_DEPTH_FUNC),
                glIsEnabled(GL_BLEND), glGetInteger(GL_BLEND_SRC_RGB), glGetInteger(GL_BLEND_DST_RGB),
                glGetInteger(GL_BLEND_SRC_ALPHA), glGetInteger(GL_BLEND_DST_ALPHA));
    }

    public boolean live(Target target) {
        return fbo == target.framebuffer() && program != 0 && vao != 0 && glIsProgram(program) && glIsVertexArray(vao)
                && glGetProgrami(program, GL_LINK_STATUS) != 0 && glGetProgrami(program, GL_DELETE_STATUS) == 0
                && glGetNamedFramebufferAttachmentParameteri(fbo, GL_COLOR_ATTACHMENT0,
                        GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME) == target.color()
                && (target.depth() <= 0 || glGetNamedFramebufferAttachmentParameteri(fbo, GL_DEPTH_ATTACHMENT,
                        GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME) == target.depth());
    }
}
