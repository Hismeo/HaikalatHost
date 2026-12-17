package com.haikalat.host.runtime;

import com.haikalat.host.resource.BorrowedTarget;
import com.kaleblangley.haikalat.core.command.CommandBuffer;
import com.kaleblangley.haikalat.core.device.ExecutionModel;
import com.kaleblangley.haikalat.core.device.RenderDevice;
import org.joml.Matrix4fc;

import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Owns one world view at a time. A reentrant view remains external and cancels open ownership. */
public final class FrameCoordinator implements NativeView {
    public enum Owner { EXTERNAL, HOST_OWNED, TRANSLATED }
    private enum Phase { INACTIVE, READY, RECORDING, RECORDED, SUBMITTING, GRAPH, FAILED, CLOSED }

    private Thread renderThread;
    private final HostFrameContext frame = new HostFrameContext();
    private final ExternalGateway.Metrics metrics;
    private Object world;
    private long frameSequence;
    private long worldGeneration;
    private long reloadGeneration;
    private long pipelineGeneration;
    private Owner owner = Owner.EXTERNAL;
    private Phase phase = Phase.INACTIVE;
    private RenderDevice device;
    private CommandBuffer commands;
    private Runnable restoreBoundary;
    private int externalDepth;

    public FrameCoordinator() { this(false); }

    public FrameCoordinator(boolean diagnostics) {
        metrics = diagnostics ? new ExternalGateway.Metrics() : null;
    }

    public boolean begin(Object currentWorld, int width, int height, BorrowedTarget target,
                         double cameraX, double cameraY, double cameraZ, Matrix4fc view, Matrix4fc projection) {
        assertThread();
        if (phase != Phase.INACTIVE || externalDepth != 0) return false;
        changeWorld(currentWorld);
        frame.capture(++frameSequence, worldGeneration, reloadGeneration, pipelineGeneration,
                width, height, target, cameraX, cameraY, cameraZ, view, projection);
        phase = Phase.READY;
        return true;
    }

    @Override public long frameId() { return activeFrame().id; }
    public long frameWorldGeneration() { return activeFrame().worldGeneration; }
    @Override public long frameReloadGeneration() { return activeFrame().reloadGeneration; }
    @Override public long framePipelineGeneration() { return activeFrame().pipelineGeneration; }
    @Override public BorrowedTarget mainTarget() { return activeFrame().mainTarget; }

    @Override public Boundaries boundaries() {
        activeFrame();
        if (metrics == null) throw new IllegalStateException("Boundary counters are not enabled");
        return new Boundaries(metrics.callbacks, metrics.forcedSubmits, metrics.submissions, metrics.playbackNs, metrics.handoffNs);
    }

    private HostFrameContext activeFrame() {
        assertThread();
        if (frame.id == 0 || phase == Phase.INACTIVE || phase == Phase.CLOSED) throw new IllegalStateException("No active render view");
        return frame;
    }

    public boolean changeWorld(Object next) {
        assertBoundary();
        if (phase == Phase.CLOSED || world == next) return false;
        discard();
        // The old renderer can now close its device and all of its index/vertex mirrors.
        device = null;
        commands = null;
        world = next;
        worldGeneration++;
        if (metrics != null) metrics.reset();
        return true;
    }

    public void reload() {
        assertBoundary();
        if (phase == Phase.CLOSED) return;
        discard();
        reloadGeneration++;
    }

    /** Graphics mode changes invalidate a recorded view without retiring unchanged world meshes. */
    public void changePipeline() {
        assertBoundary();
        if (phase == Phase.CLOSED) return;
        discard();
        pipelineGeneration++;
    }

    /** Hand off the last valid prefix before GameRenderer can dispatch AFTER_LEVEL. */
    public void finish() { endView(true); }

    /** A failed enclosing renderer cannot publish or replay its unfinished work. */
    public void abort() { endView(false); }

    private void endView(boolean completed) {
        assertBoundary();
        if (phase == Phase.CLOSED) return;
        if (externalDepth != 0) throw new IllegalStateException("Cannot end a view inside a callback");
        try {
            if (completed && phase == Phase.RECORDED) submit();
        } finally {
            discard();
            phase = Phase.INACTIVE;
            frame.release();
        }
    }

    public void close() {
        abort();
        phase = Phase.CLOSED;
        world = null;
        device = null;
        commands = null;
    }

    @Override public boolean canOwnStage() {
        return Thread.currentThread() == renderThread && phase == Phase.READY && externalDepth == 0 && owner == Owner.EXTERNAL
                && currentView();
    }

    /** Unlike a standalone post pass, a world pass requires a live borrowed destination. */
    public boolean canOwnWorld(Object currentWorld) {
        return currentWorld != null && world == currentWorld && frame.mainTarget != null && canOwnStage();
    }

    private boolean currentView() {
        return frame.worldGeneration == worldGeneration && frame.reloadGeneration == reloadGeneration
                && frame.pipelineGeneration == pipelineGeneration
                && (frame.mainTarget == null || frame.mainTarget.isCurrent());
    }

    /**
     * A known PostPass owns just its prepared quad. GameRenderer may invoke the same
     * path after renderLevel, when no world view is open. A foreign callback, a stale
     * view or an already executing pass must leave the entire operation in Blaze3D.
     */
    public boolean translatedPass(BooleanSupplier prepare, Runnable issue) {
        assertThread();
        if (externalDepth != 0 || phase != Phase.INACTIVE && !canOwnStage()) return false;
        Phase previous = phase;
        owner = Owner.TRANSLATED;
        phase = Phase.GRAPH;
        try {
            if (!prepare.getAsBoolean() || previous == Phase.READY && !currentView()) return false;
            issue.run();
            return true;
        } catch (RuntimeException | Error failure) {
            // The upload may have consumed its mesh, even when graph playback failed.
            if (previous == Phase.READY) phase = Phase.FAILED;
            throw failure;
        } finally {
            owner = Owner.EXTERNAL;
            if (phase == Phase.GRAPH) phase = previous;
        }
    }

    @Override
    public void recordNative(RenderDevice device, Runnable boundary, Consumer<CommandBuffer> recorder) {
        record(Owner.HOST_OWNED, device, boundary, recorder);
    }

    @Override
    public void recordTranslated(RenderDevice device, Runnable boundary, Consumer<CommandBuffer> recorder) {
        record(Owner.TRANSLATED, device, boundary, recorder);
    }

    /** Record a bounded run with all its resources valid up to the following submit or handoff. */
    public void record(Owner stageOwner, RenderDevice targetDevice, Runnable boundary, Consumer<CommandBuffer> recorder) {
        assertThread();
        if (Objects.requireNonNull(stageOwner) == Owner.EXTERNAL || !canOwnStage()) throw new IllegalStateException("Stage is external");
        Objects.requireNonNull(targetDevice, "targetDevice");
        restoreBoundary = Objects.requireNonNull(boundary);
        owner = stageOwner;
        phase = Phase.RECORDING;
        try {
            if (device != targetDevice) {
                if (targetDevice.executionModel() != ExecutionModel.IMMEDIATE) {
                    throw new IllegalArgumentException("Blaze3D handoff requires an immediate device");
                }
                commands = Objects.requireNonNull(targetDevice.createCommandBuffer());
                device = targetDevice;
            }
            recorder.accept(commands);
            phase = Phase.RECORDED;
        } catch (RuntimeException | Error failure) {
            discard();
            throw failure;
        }
    }

    /** Submitted work must never be replayed as vanilla after this call starts executing it. */
    @Override public void submit() {
        assertBoundary();
        if (phase != Phase.RECORDED) return;
        if (!currentView()) {
            phase = Phase.FAILED;
            discard();
            throw new IllegalStateException("Render target changed before submission");
        }
        phase = Phase.SUBMITTING;
        try {
            if (commands.commandCount() != 0) ExternalGateway.submit(device, commands, restoreBoundary, metrics);
        } catch (RuntimeException | Error failure) {
            // A prefix or the restoration itself may already be externally visible.
            phase = Phase.FAILED;
            throw failure;
        } finally {
            discard();
        }
    }

    public void external(Runnable original) {
        Objects.requireNonNull(original);
        long before = metrics == null ? 0 : metrics.submissions;
        submit();
        if (metrics != null) {
            metrics.callbacks++;
            metrics.forcedSubmits += metrics.submissions - before;
        }
        externalDepth++;
        try {
            original.run();
        } catch (RuntimeException | Error failure) {
            if (phase == Phase.READY) phase = Phase.FAILED;
            throw failure;
        } finally {
            externalDepth--;
        }
    }

    private void discard() {
        if (owner != Owner.EXTERNAL && commands != null) commands.reset();
        restoreBoundary = null;
        owner = Owner.EXTERNAL;
        if (phase == Phase.RECORDING || phase == Phase.RECORDED || phase == Phase.SUBMITTING) phase = Phase.READY;
    }

    private void assertBoundary() {
        assertThread();
        if (phase == Phase.RECORDING || phase == Phase.SUBMITTING || phase == Phase.GRAPH) {
            throw new IllegalStateException("Reentrant render boundary during " + phase);
        }
    }

    private void assertThread() {
        Thread current = Thread.currentThread();
        if (renderThread == null) renderThread = current;
        if (renderThread != current) throw new IllegalStateException("Frame coordinator used off the render thread");
    }
}
