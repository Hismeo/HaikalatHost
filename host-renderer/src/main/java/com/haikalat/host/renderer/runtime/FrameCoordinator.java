package com.haikalat.host.renderer.runtime;

import com.haikalat.host.renderer.api.interop.Target;
import com.haikalat.host.renderer.api.interop.Targets;

/** Only the render thread may cross a frame or submission boundary. */
public final class FrameCoordinator {
    private enum Phase { IDLE, VIEW, SUBMITTING, FAILED, CLOSED }
    private final Thread owner = Thread.currentThread();
    private Phase phase = Phase.IDLE;
    private long generation = 1, frame;
    private Targets targets;
    private Target main;

    public void checkThread() {
        if (Thread.currentThread() != owner) throw new IllegalStateException("Wrong render thread");
    }

    public boolean begin(Targets targets) {
        checkThread();
        if (phase != Phase.IDLE) return false;
        Target start = targets.find(Target.Slot.MAIN);
        if (start == null || !start.valid()) return false;
        this.targets = targets;
        main = start;
        phase = Phase.VIEW;
        frame++;
        return true;
    }

    public long generation() { return generation; }
    public long frame() { return frame; }
    public boolean active() { return phase != Phase.IDLE && phase != Phase.CLOSED; }

    public void checkView() { revalidate(true); }

    public Target submitting() {
        checkView();
        phase = Phase.SUBMITTING;
        return main;
    }

    /** Only adopt a replacement after the old target's prefix has been fully consumed. */
    public void revalidate(boolean pending) {
        checkThread();
        if (phase != Phase.VIEW) throw new IllegalStateException("Frame is " + phase);
        var latest = targets.find(Target.Slot.MAIN);
        if (main.equals(latest)) return;
        if (!pending && latest != null && latest.valid()) {
            main = latest;
            return;
        }
        phase = Phase.FAILED;
        throw new IllegalStateException("Main framebuffer replaced during a view");
    }

    public void completed(boolean ok) {
        checkThread();
        if (phase != Phase.SUBMITTING) throw new IllegalStateException("No pending submission");
        phase = ok ? Phase.VIEW : Phase.FAILED;
    }

    public void end() {
        checkThread();
        if (phase != Phase.VIEW && phase != Phase.FAILED) throw new IllegalStateException("Invalid end of view");
        phase = Phase.IDLE;
        targets = null;
        main = null;
    }

    public void invalidate() {
        checkThread();
        if (phase != Phase.IDLE) throw new IllegalStateException("Reload during " + phase);
        generation++;
    }

    public void close() { invalidate(); phase = Phase.CLOSED; }
}
