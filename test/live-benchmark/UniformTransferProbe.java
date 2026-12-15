import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL;

import java.nio.FloatBuffer;
import java.util.Arrays;
import java.util.Locale;

import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL45C.*;

/** Test the driver cost of reading applied uniforms from one program and updating a private one. */
public final class UniformTransferProbe {
    private static final String SOURCE = """
            #version 460 core
            out gl_PerVertex { vec4 gl_Position; };
            uniform mat4 A, B;
            uniform int shape;
            uniform sampler2D tex2, tex0;
            uniform vec4 color, fog;
            uniform float nearZ, farZ;
            void main() {
                gl_Position = A * B * (texture(tex0, vec2(nearZ)) + texture(tex2, vec2(farZ))
                    + color + fog + vec4(shape));
            }
            """;
    private static final String[] NAMES = {"A", "B", "shape", "tex2", "tex0", "color", "nearZ", "farZ", "fog"};
    private static final int[] SIZES = {16, 16, 1, 1, 1, 4, 1, 1, 4};
    private final int src = program(), dst = program();
    private final int[] from = new int[9], to = new int[9], ints = new int[9];
    private final FloatBuffer[] floats = new FloatBuffer[9];

    private static int program() {
        int p = glCreateShaderProgramv(GL_VERTEX_SHADER, SOURCE);
        if (glGetProgrami(p, GL_LINK_STATUS) == 0) throw new IllegalStateException(glGetProgramInfoLog(p));
        return p;
    }

    private UniformTransferProbe() {
        for (int i = 0; i < 9; i++) {
            from[i] = glGetUniformLocation(src, NAMES[i]);
            to[i] = glGetUniformLocation(dst, NAMES[i]);
            if (from[i] < 0 || to[i] < 0) throw new IllegalStateException(NAMES[i]);
            floats[i] = BufferUtils.createFloatBuffer(SIZES[i]);
            for (int j = 0; j < SIZES[i]; j++) floats[i].put(j, i * 0.125f + j);
            ints[i] = i;
            write(i, src, from[i]);
        }
        glUseProgram(src);
    }

    private void read(int i) {
        if (i >= 2 && i <= 4) ints[i] = glGetUniformi(src, from[i]);
        else glGetUniformfv(src, from[i], floats[i]);
    }

    private void write(int i, int program, int location) {
        if (i >= 2 && i <= 4) glProgramUniform1i(program, location, ints[i]);
        else if (SIZES[i] == 1) glProgramUniform1f(program, location, floats[i].get(0));
        else if (SIZES[i] == 4) glProgramUniform4fv(program, location, floats[i]);
        else glProgramUniformMatrix4fv(program, location, false, floats[i]);
    }

    private void measure(boolean grouped) {
        long[] samples = new long[4096];
        for (int n = -1024; n < samples.length; n++) {
            glUniform1f(from[6], n);
            if (glGetInteger(GL_CURRENT_PROGRAM) != src) throw new IllegalStateException("Wrong program");
            long begin = System.nanoTime();
            if (grouped) {
                for (int i = 0; i < 9; i++) read(i);
                for (int i = 0; i < 9; i++) write(i, dst, to[i]);
            } else {
                for (int i = 0; i < 9; i++) {
                    read(i);
                    write(i, dst, to[i]);
                }
            }
            if (glGetUniformf(dst, to[6]) != n) throw new IllegalStateException("Stale dynamic value");
            if (n >= 0) samples[n] = System.nanoTime() - begin;
        }
        for (int i = 0; i < 9; i++) {
            if (i >= 2 && i <= 4) {
                if (glGetUniformi(dst, to[i]) != ints[i]) throw new IllegalStateException(NAMES[i]);
            } else {
                FloatBuffer readback = BufferUtils.createFloatBuffer(SIZES[i]);
                glGetUniformfv(dst, to[i], readback);
                if (!readback.equals(floats[i])) throw new IllegalStateException(NAMES[i]);
            }
        }
        if (glGetError() != GL_NO_ERROR) throw new IllegalStateException("GL error");
        Arrays.sort(samples);
        System.out.printf(Locale.ROOT, "%-12s %6.2f %6.2f %6.2f%n", grouped ? "grouped" : "interleaved",
                samples[2048] / 1000., samples[3891] / 1000., samples[4055] / 1000.);
    }

    public static void main(String[] args) {
        if (!glfwInit()) throw new IllegalStateException("GLFW initialization failed");
        long window = 0;
        try {
            glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
            glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 4);
            glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 6);
            glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE);
            window = glfwCreateWindow(128, 128, "Uniform transfer", 0, 0);
            if (window == 0) throw new IllegalStateException("Missing GL 4.6 core context");
            glfwMakeContextCurrent(window);
            GL.createCapabilities();
            System.out.println(glGetString(GL_RENDERER) + " " + glGetString(GL_VERSION));
            System.out.println("mode          p50_us p95_us p99_us");
            var probe = new UniformTransferProbe();
            for (boolean grouped : new boolean[]{false, true, true, false, true, false})
                probe.measure(grouped);
            glUseProgram(0);
            glDeleteProgram(probe.src);
            glDeleteProgram(probe.dst);
        } finally {
            if (window != 0) glfwDestroyWindow(window);
            glfwTerminate();
        }
    }
}
