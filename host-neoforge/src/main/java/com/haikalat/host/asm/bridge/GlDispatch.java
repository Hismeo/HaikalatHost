package com.haikalat.host.asm.bridge;

import com.haikalat.host.asm.fallback.Original;
import com.haikalat.host.asm.translate.ArrayDraw;
import com.haikalat.host.renderer.api.event.StageHooks.Stage;
import com.haikalat.host.renderer.api.interop.ExternalDraw;
import com.haikalat.host.renderer.api.interop.Target;
import org.lwjgl.glfw.GLFW;
import static org.lwjgl.opengl.GL46C.*;

/** Only transformed callers within a certified, synchronous callback may record work. */
public final class GlDispatch {
    private static final ThreadLocal<Scope> CURRENT = new ThreadLocal<>();
    private static final boolean TRANSLATE = Boolean.getBoolean("haikalathost.asm.translate");

    @FunctionalInterface
    public interface Activation { void apply(Stage stage, boolean separate); }

    public static Scope event(Stage stage, boolean separate, Target target, ExternalDraw access, boolean covered) {
        if (!covered || CURRENT.get() != null || !target.valid()) {
            access.beforeRealGl();
            return Scope.DIRECT;
        }
        long context = GLFW.glfwGetCurrentContext();
        if (context == 0) {
            access.beforeRealGl();
            return Scope.DIRECT;
        }
        var scope = new Scope(stage, separate, target, access, context);
        CURRENT.set(scope);
        return scope;
    }

    public static void listener(boolean verified) {
        var scope = CURRENT.get();
        if (scope == null) return;
        scope.verified = verified;
        if (!verified) scope.barrier();
    }

    /** Inserted only on the taken body of an audited early-return guard. */
    public static void beforeUnknown() {
        var scope = CURRENT.get();
        if (scope != null && scope.verified) {
            scope.verified = false;
            scope.barrier();
        }
    }

    public static int returned() {
        var scope = CURRENT.get();
        if (scope != null) {
            scope.verified = false;
            scope.finish();
            int changed = scope.dirtyTextures;
            scope.dirtyTextures = 0;
            return changed;
        }
        return 0;
    }

    public static void glBindTexture(int target, int texture) { bind(false, target, texture); }
    public static void glBindTextureC(int target, int texture) { bind(true, target, texture); }
    public static void glDrawArrays(int mode, int first, int count) { arrays(false, mode, first, count); }
    public static void glDrawArraysC(int mode, int first, int count) { arrays(true, mode, first, count); }

    private static void bind(boolean core, int target, int texture) {
        var scope = CURRENT.get();
        if (scope == null || !scope.enter()) {
            Original.bind(core, target, texture);
            return;
        }
        try {
            scope.barrier();
            Original.bind(core, target, texture);
            if (target == GL_TEXTURE_2D) {
                int unit = glGetInteger(GL_ACTIVE_TEXTURE) - GL_TEXTURE0;
                if (unit >= 0 && unit < 32) scope.dirtyTextures |= 1 << unit;
            }
        } finally {
            scope.inside = false;
        }
    }

    private static void arrays(boolean core, int mode, int first, int count) {
        var scope = CURRENT.get();
        if (scope == null || !scope.enter()) {
            Original.arrays(core, mode, first, count);
            return;
        }
        try {
            if (!scope.physical) scope.barrier();
            if (TRANSLATE && scope.draw.record(scope.target, scope.access, mode, first, count)) {
                scope.pending = true;
                return;
            }
            scope.finish();
            Original.arrays(core, mode, first, count);
        } finally {
            scope.inside = false;
        }
    }

    public static final class Scope implements AutoCloseable {
        private static final Scope DIRECT = new Scope(null, false, null, null, 0);
        private final ArrayDraw draw = new ArrayDraw();
        private final ExternalDraw access;
        private final Target target;
        private final long context;
        public final Stage stage;
        public final boolean separate;
        private boolean inside, verified, physical, pending;
        private int dirtyTextures;
        private Activation activation;

        private Scope(Stage stage, boolean separate, Target target, ExternalDraw access, long context) {
            this.stage = stage;
            this.separate = separate;
            this.target = target;
            this.access = access;
            this.context = context;
            physical = access == null;
        }

        /** Arm only the current verified scope. The shared direct scope never retains view state. */
        public boolean defer(Activation setup) {
            if (physical) return false;
            if (activation != null || CURRENT.get() != this) throw new IllegalStateException("Invalid stage setup");
            activation = setup;
            return true;
        }

        private boolean enter() {
            if (!verified || inside || GLFW.glfwGetCurrentContext() != context) return false;
            inside = true;
            return true;
        }

        private void barrier() {
            draw.invalidate();
            pending = false;
            access.beforeRealGl();
            if (!physical) {
                physical = true;
                if (activation != null) activation.apply(stage,separate);
            }
        }

        public int dirtyTextures() { return dirtyTextures; }
        public boolean physical() { return physical; }

        public void finish() {
            draw.invalidate();
            if (pending) {
                pending = false;
                access.finish();
            }
        }

        @Override public void close() {
            if (this == DIRECT) return;
            if (CURRENT.get() != this) throw new IllegalStateException("Expired GL scope");
            CURRENT.remove();
            finish();
        }
    }

    private GlDispatch() {}
}
