import org.lwjgl.opengl.GL;

import java.util.Arrays;
import java.util.Locale;

import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL45C.*;

/**
 * Isolate post-swap CPU waits from Minecraft, terrain and VAO count. Run in a separate JVM.
 * All cases present every frame. The spin is a controlled CPU load and never runs in the game.
 */
public final class DriverOverlapProbe {
    private enum Mode { SWAP_ONLY, BIND, QUERY_FIRST, CPU_FIRST, CPU_LAST }
    private static final int SAMPLES = 600;

    public static void main(String[] args) {
        if (!glfwInit()) throw new IllegalStateException("GLFW initialization failed");
        long window = 0;
        try {
            glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
            glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 4);
            glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 6);
            glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE);
            window = glfwCreateWindow(1280, 720, "Driver overlap", 0, 0);
            if (window == 0) throw new IllegalStateException("Missing GL 4.6 core context");
            glfwMakeContextCurrent(window);
            glfwSwapInterval(0);
            GL.createCapabilities();
            if (Arrays.asList(args).contains("--sync-debug")) glEnable(GL_DEBUG_OUTPUT_SYNCHRONOUS);
            System.out.println(glGetString(GL_RENDERER) + " " + glGetString(GL_VERSION)
                    + " synchronous-debug=" + glIsEnabled(GL_DEBUG_OUTPUT_SYNCHRONOUS));
            System.out.println("mode            pre_us   bind_us   swap_us  frame_us (independent medians)");
            int a = glCreateVertexArrays(), b = glCreateVertexArrays();
            for (Mode mode : Mode.values()) measure(window, a, b, mode);
            glDeleteVertexArrays(a);
            glDeleteVertexArrays(b);
        } finally {
            if (window != 0) glfwDestroyWindow(window);
            glfwTerminate();
        }
    }

    private static void measure(long window, int a, int b, Mode mode) {
        long[][] times = new long[4][SAMPLES];
        glBindVertexArray(a);
        for (int i = -100; i < SAMPLES; i++) {
            long start = System.nanoTime();
            glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);
            if (mode == Mode.CPU_FIRST) cpuWork();
            if (mode == Mode.QUERY_FIRST && glGetInteger(GL_CURRENT_PROGRAM) != 0) {
                throw new IllegalStateException("Unexpected program");
            }
            long beforeBind = System.nanoTime();
            if (mode != Mode.SWAP_ONLY) glBindVertexArray(b);
            long afterBind = System.nanoTime();
            if (mode != Mode.SWAP_ONLY) glBindVertexArray(a);
            if (mode == Mode.CPU_LAST) cpuWork();
            long beforeSwap = System.nanoTime();
            glfwSwapBuffers(window);
            long end = System.nanoTime();
            if (i < 0) continue;
            times[0][i] = beforeBind - start;
            times[1][i] = afterBind - beforeBind;
            times[2][i] = end - beforeSwap;
            times[3][i] = end - start;
        }
        if (glGetError() != GL_NO_ERROR) throw new IllegalStateException("GL error in " + mode);
        System.out.printf("%-12s", mode);
        for (long[] series : times) {
            Arrays.sort(series);
            System.out.printf(Locale.ROOT, "%10.2f", (series[SAMPLES / 2 - 1] + series[SAMPLES / 2]) / 2000.0);
        }
        System.out.println();
    }

    private static void cpuWork() {
        long start = System.nanoTime();
        while (System.nanoTime() - start < 600_000L) Thread.onSpinWait();
    }
}
