package com.haikalat.host.renderer.graph.submit;

import com.haikalat.host.renderer.graph.pipeline.Recorder;
import org.lwjgl.BufferUtils;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import static org.lwjgl.opengl.GL46C.*;

/**
 * Bindings actually modified by the world passes. Core's full HostGlState also
 * visits all indexed buffers and image units. The optional culler saves its own SSBOs.
 */
public final class GraphicsState {
    private final int[] textures = new int[12];
    private final int[] samplers = new int[12];
    private int program, vao, active, drawFbo, readFbo, indirect, depthFunc, srcRgb, dstRgb, srcAlpha, dstAlpha;
    private int equationRgb, equationAlpha;
    private boolean offsetEnabled, offsetTouched, masked;
    private final java.nio.ByteBuffer writeMask = BufferUtils.createByteBuffer(4);
    private float offsetFactor, offsetUnits, offsetClamp;
    private boolean depth, writeDepth, blend, cull, scissor, srgb, primitiveRestart;
    private final IntBuffer viewport = BufferUtils.createIntBuffer(4);
    private final FloatBuffer clear = BufferUtils.createFloatBuffer(4);

    private boolean clearColor, clearDepth, geometry, vertexInput, indirectBuffer, blendParameters;
    private double depthValue;

    public void save(int units, boolean touchesColorClear, boolean touchesDepthClear) {
        save(units, touchesColorClear, touchesDepthClear, Recorder.ALL, false);
    }

    /** A Core indirect binding scope already owns the program, VAO and indirect buffer.
     * The graph always sets its viewport, FBO, blend enable, sRGB, scissor and depth mask. */
    public void save(int units, boolean touchesColorClear, boolean touchesDepthClear,
                     int effects, boolean coreBindings) {
        geometry = (effects & Recorder.GEOMETRY) != 0;
        vertexInput = geometry && !coreBindings;
        indirectBuffer = (effects & Recorder.INDIRECT_BUFFER) != 0 && !coreBindings;
        blendParameters = (effects & Recorder.BLEND_PARAMETERS) != 0;
        if (vertexInput) {
            program = glGetInteger(GL_CURRENT_PROGRAM);
            vao = glGetInteger(GL_VERTEX_ARRAY_BINDING);
        }
        if (indirectBuffer) indirect = glGetInteger(GL_DRAW_INDIRECT_BUFFER_BINDING);
        drawFbo = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
        readFbo = glGetInteger(GL_READ_FRAMEBUFFER_BINDING);
        if (units > 0) active = glGetInteger(GL_ACTIVE_TEXTURE);
        for (int i = 0; i < units; i++) {
            textures[i] = glGetIntegeri(GL_TEXTURE_BINDING_2D, i);
            samplers[i] = glGetIntegeri(GL_SAMPLER_BINDING, i);
            if (samplers[i] != 0) glBindSampler(i,0);
        }
        writeDepth = glGetBoolean(GL_DEPTH_WRITEMASK);
        blend = glIsEnabled(GL_BLEND);
        offsetTouched = false;
        if (geometry) {
            depth = glIsEnabled(GL_DEPTH_TEST);
            depthFunc = glGetInteger(GL_DEPTH_FUNC);
            cull = glIsEnabled(GL_CULL_FACE);
            offsetEnabled = glIsEnabled(GL_POLYGON_OFFSET_FILL);
            if (offsetEnabled) glDisable(GL_POLYGON_OFFSET_FILL);
            primitiveRestart = glIsEnabled(GL_PRIMITIVE_RESTART);
            if (primitiveRestart) glDisable(GL_PRIMITIVE_RESTART);
        }
        scissor = glIsEnabled(GL_SCISSOR_TEST);
        srgb = glIsEnabled(GL_FRAMEBUFFER_SRGB);
        if (blendParameters) {
            srcRgb = glGetInteger(GL_BLEND_SRC_RGB);
            dstRgb = glGetInteger(GL_BLEND_DST_RGB);
            srcAlpha = glGetInteger(GL_BLEND_SRC_ALPHA);
            dstAlpha = glGetInteger(GL_BLEND_DST_ALPHA);
            equationRgb = glGetInteger(GL_BLEND_EQUATION_RGB);
            equationAlpha = glGetInteger(GL_BLEND_EQUATION_ALPHA);
        }
        glGetIntegerv(GL_VIEWPORT, viewport);
        clearColor = touchesColorClear;
        clearDepth = touchesDepthClear;
        if (clearColor) glGetFloatv(GL_COLOR_CLEAR_VALUE, clear);
        if (clearDepth) {
            depthValue = glGetDouble(GL_DEPTH_CLEAR_VALUE);
            if (depthValue != 1.0) glClearDepth(1.0);
        }
    }

    // Core 0.29.2 does not expose depth bias as a typed command. Save factors only
    // if a sign actually draws and restore them even after an interrupted submission.
    public void beginTextOffset() { beginOffset(-1,-10); }
    public void beginBorderOffset() { beginOffset(-3,-3); }

    private void beginOffset(float factor, float units) {
        if (!offsetTouched) {
            offsetFactor = glGetFloat(GL_POLYGON_OFFSET_FACTOR);
            offsetUnits = glGetFloat(GL_POLYGON_OFFSET_UNITS);
            offsetClamp = glGetFloat(GL_POLYGON_OFFSET_CLAMP);
            offsetTouched = true;
        }
        glPolygonOffset(factor, units);
        glEnable(GL_POLYGON_OFFSET_FILL);
    }

    public static void endOffset() { glDisable(GL_POLYGON_OFFSET_FILL); }

    public void beginWaterMask() {
        glGetBooleani_v(GL_COLOR_WRITEMASK,0,writeMask);
        masked = true;
        glColorMaski(0,false,false,false,false);
    }

    public void endWaterMask() {
        glColorMaski(0,writeMask.get(0)!=0,writeMask.get(1)!=0,writeMask.get(2)!=0,writeMask.get(3)!=0);
        masked = false;
    }

    public void restore(int units) {
        if (masked) endWaterMask();
        if (offsetTouched) {
            glPolygonOffsetClamp(offsetFactor,offsetUnits,offsetClamp);
            flag(GL_POLYGON_OFFSET_FILL, offsetEnabled);
        } else if (geometry && offsetEnabled) glEnable(GL_POLYGON_OFFSET_FILL);
        if (drawFbo == readFbo) {
            glBindFramebuffer(GL_FRAMEBUFFER, drawFbo);
        } else {
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, drawFbo);
            glBindFramebuffer(GL_READ_FRAMEBUFFER, readFbo);
        }
        glViewport(viewport.get(0), viewport.get(1), viewport.get(2), viewport.get(3));
        if (vertexInput) {
            glUseProgram(program);
            glBindVertexArray(vao);
        }
        if (indirectBuffer) glBindBuffer(GL_DRAW_INDIRECT_BUFFER, indirect);
        if (units > 0) {
            for (int i = 0; i < units; i++) {
                // Zero with glBindTextureUnit would clear unrelated cubemaps and arrays.
                if (textures[i] == 0) {
                    glActiveTexture(GL_TEXTURE0 + i);
                    glBindTexture(GL_TEXTURE_2D, 0);
                } else glBindTextureUnit(i, textures[i]);
                glBindSampler(i,samplers[i]);
            }
            glActiveTexture(active);
        }
        glDepthMask(writeDepth);
        flag(GL_BLEND, blend);
        if (geometry) {
            flag(GL_DEPTH_TEST, depth);
            glDepthFunc(depthFunc);
            flag(GL_CULL_FACE, cull);
            if (primitiveRestart) glEnable(GL_PRIMITIVE_RESTART);
        }
        if (blendParameters) {
            glBlendFuncSeparate(srcRgb, dstRgb, srcAlpha, dstAlpha);
            glBlendEquationSeparate(equationRgb, equationAlpha);
        }
        flag(GL_SCISSOR_TEST, scissor);
        flag(GL_FRAMEBUFFER_SRGB, srgb);
        if (clearColor) glClearColor(clear.get(0), clear.get(1), clear.get(2), clear.get(3));
        if (clearDepth && depthValue != 1.0) glClearDepth(depthValue);
    }

    private static void flag(int cap, boolean enabled) {
        if (enabled) glEnable(cap); else glDisable(cap);
    }
}
