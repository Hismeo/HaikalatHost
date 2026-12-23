package com.haikalat.host.minecraft.lifecycle;

import com.haikalat.host.bootstrap.HostOptions;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GLCapabilities;
import org.lwjgl.system.Platform;

import static org.lwjgl.opengl.GL46C.*;

//TODO GOTOTEST!
/** Scope the Windows NVIDIA submission workaround to the context rendering the Host world.
 * Never install a callback, change GL_DEBUG_OUTPUT or take ownership of a pre-existing flag. */
final class NvidiaSubmission implements AutoCloseable {
    private long context;
    private GLCapabilities dispatch;

    static boolean eligible(Platform platform, String vendor, int flags, boolean synchronous) {
        return platform == Platform.WINDOWS && "NVIDIA Corporation".equals(vendor)
                && (flags & GL_CONTEXT_FLAG_DEBUG_BIT) == 0 && !synchronous;
    }

    void acquire() {
        if (!HostOptions.NVIDIA_SYNC_DEBUG || context != 0) return;
        long current = GLFW.glfwGetCurrentContext();
        if (current == 0 || !eligible(Platform.get(), glGetString(GL_VENDOR),
                glGetInteger(GL_CONTEXT_FLAGS), glIsEnabled(GL_DEBUG_OUTPUT_SYNCHRONOUS))) return;
        glEnable(GL_DEBUG_OUTPUT_SYNCHRONOUS);
        dispatch = GL.getCapabilities();
        context = current;
    }

    @Override public void close() {
        if (context == 0) return;
        try {
            if (context == GLFW.glfwGetCurrentContext() && dispatch == GL.getCapabilities()) {
                glDisable(GL_DEBUG_OUTPUT_SYNCHRONOUS);
            }
        } finally {
            context = 0;
            dispatch = null;
        }
    }
}
