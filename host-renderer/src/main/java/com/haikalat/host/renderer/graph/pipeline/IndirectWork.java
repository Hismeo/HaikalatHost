package com.haikalat.host.renderer.graph.pipeline;

import static org.lwjgl.opengl.GL46C.*;

/** A private indirect table that may require a compute pass before drawing. */
public interface IndirectWork {
    /** Number of SSBO bindings to preserve starting at binding 1, or zero to reuse. */
    int prepare(Clip clip);
    void submitted();

    /** All renderers in the segment share these settings until the next external call. */
    final class Clip {
        private int depth, winding;
        public void reset() { depth = winding = 0; }

        public boolean standardDepth() {
            if (depth == 0) depth = !glIsEnabled(GL_DEPTH_CLAMP)
                    && glGetInteger(GL_CLIP_DEPTH_MODE) == GL_NEGATIVE_ONE_TO_ONE ? 1 : -1;
            return depth > 0;
        }

        public boolean standardWinding() {
            if (winding == 0) winding = glGetInteger(GL_FRONT_FACE) == GL_CCW
                    && glGetInteger(GL_CULL_FACE_MODE) == GL_BACK
                    && glGetInteger(GL_CLIP_ORIGIN) == GL_LOWER_LEFT ? 1 : -1;
            return winding > 0;
        }
    }
}
