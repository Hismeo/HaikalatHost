package com.haikalat.host.asm.translate;

import com.haikalat.host.asm.state.DrawState;
import com.haikalat.host.renderer.api.interop.ExternalDraw;
import com.haikalat.host.renderer.api.interop.Target;
import static org.lwjgl.opengl.GL46C.*;

public final class ArrayDraw {
    private DrawState snapshot;

    public boolean record(Target target, ExternalDraw stream, int mode, int first, int count) {
        if (first < 0 || count < 0 || count > Integer.MAX_VALUE - first
                || mode != GL_TRIANGLES && mode != GL_TRIANGLE_STRIP && mode != GL_LINES) return false;
        if (snapshot == null) {
            var state = DrawState.capture();
            if (!state.live(target)) return false;
            snapshot = state;
        }
        return stream.recordArrays(mode, first, count);
    }

    public void invalidate() { snapshot = null; }
}
