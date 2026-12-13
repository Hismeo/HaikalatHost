package com.haikalat.host.runtime;

import com.haikalat.host.resource.BorrowedTarget;
import com.kaleblangley.haikalat.core.command.CommandBuffer;
import com.kaleblangley.haikalat.core.device.ExecutionModel;
import com.kaleblangley.haikalat.core.device.RenderDevice;
import org.joml.Matrix4fc;

import java.util.Objects;
import java.util.function.Consumer;

/** Owns one world view at a time. A reentrant view remains external and cancels open ownership. */
public final class FrameCoordinator implements NativeView {
    public enum Owner { EXTERNAL, HOST_OWNED, TRANSLATED }
    private enum Phase { INACTIVE, READY, RECORDING, RECORDED, SUBMITTING, FAILED, CLOSED }

    private Thread renderThread;
    private final HostFrameContext frame = new HostFrameContext();
    private final ExternalGateway.Metrics metrics;
    private Object world;
    private long frameSequence;
    private long worldGeneration;
    private long reloadGeneration;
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
        frame.capture(++frameSequence, worldGeneration, reloadGeneration,
                width, height, target, cameraX, cameraY, cameraZ, view, projection);
        phase = Phase.READY;
        return true;
    }

    @Override public long frameId() { return activeFrame().id; }
    public long frameWorldGeneration() { return activeFrame().worldGeneration; }
    @Override public long frameReloadGeneration() { return activeFrame().reloadGeneration; }
    @Override public BorrowedTarget mainTarget() { return activeFrame().mainTarget; }

    @Override public Boundaries boundaries() {
        activeFrame();
        if (metrics == null) throw new IllegalStateException("Boundary counters are not enabled");
        return new Boundaries(metrics.callbacks, metrics.forcedSubmits, metrics.submissions, metrics.playbackNs, metrics.handoffNs);
    }

    private HostFrameContext activeFrame() {
        assertThread();
        if (phase == Phase.INACTIVE || phase == Phase.CLOSED) throw new IllegalStateException("No active render view");
        return frame;
    }

    public boolean changeWorld(Object next) {
        assertBoundary();
        if (phase == Phase.CLOSED || world == next) return false;
        discard();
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

    public void finish() {
        assertBoundary();
        if (phase == Phase.CLOSED) return;
        if (externalDepth != 0) throw new IllegalStateException("Cannot end a view inside a callback");
        discard();
        phase = Phase.INACTIVE;
        frame.release();
    }

    public void close() {
        finish();
        phase = Phase.CLOSED;
        world = null;
        device = null;
        commands = null;
    }

    @Override public boolean canOwnStage() {
        return Thread.currentThread() == renderThread && phase == Phase.READY && externalDepth == 0 && owner == Owner.EXTERNAL
                && frame.worldGeneration == worldGeneration && frame.reloadGeneration == reloadGeneration;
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
        if (phase == Phase.RECORDING || phase == Phase.SUBMITTING) {
            throw new IllegalStateException("Reentrant render boundary during " + phase);
        }
    }

    private void assertThread() {
        Thread current = Thread.currentThread();
        if (renderThread == null) renderThread = current;
        if (renderThread != current) throw new IllegalStateException("Frame coordinator used off the render thread");
    }
}
