package com.haikalat.host.client;

import com.mojang.blaze3d.systems.RenderSystem;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/** A render-thread handoff. All listeners in one invocation record into the same ordered pass. */
public final class RenderStage {
    public static final RenderStage AFTER_PARTICLES = new RenderStage();
    public static final RenderStage HUD = new RenderStage();
    /** A cooperating shadow renderer invokes this stage while its attachments are live. */
    public static final RenderStage SHADOW = new RenderStage();

    private final List<Registration> listeners = new CopyOnWriteArrayList<>();
    // Render-thread only. Used to drain the outer pass on synchronous reentry.
    private static RenderContext recording;

    public AutoCloseable register(Consumer<RenderContext> listener) {
        var registration = new Registration(Objects.requireNonNull(listener));
        listeners.add(registration);
        return registration;
    }

    /** Host draws are unavailable before GL initialization or on the vanilla fallback path. */
    public static boolean isAvailable() { return HostRenderSupport.isEnabled(); }

    public boolean hasListeners() {
        return !listeners.isEmpty();
    }

    /** The owner supplies a fresh view when its camera changes and finishes its earlier batches first. */
    public void render(RenderView view, PassTarget target) {
        RenderSystem.assertOnRenderThread();
        if (!isAvailable() || !hasListeners()) return;
        flushRecording();
        RenderContext outer = recording;
        // Also gives a standalone renderer a frame scope when invoked outside the game's frame.
        try (var frame = FrameMatrices.enter()) {
            var pass = new RenderContext(view, target, frame);
            recording = pass;
            try {
                for (var listener : listeners) listener.callback.accept(pass);
                pass.flush();
            } finally {
                recording = outer;
                pass.discard();
            }
        }
    }

    static void flushRecording() {
        if (recording != null) recording.flush();
    }

    static boolean isRecording(RenderContext pass) {
        return recording == pass;
    }

    private final class Registration implements AutoCloseable {
        private final Consumer<RenderContext> callback;

        private Registration(Consumer<RenderContext> callback) { this.callback = callback; }

        @Override
        public void close() { listeners.remove(this); }
    }
}
