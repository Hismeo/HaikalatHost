package com.haikalat.host.runtime;

import com.haikalat.host.resource.BorrowedTarget;
import com.kaleblangley.haikalat.core.command.CommandBuffer;
import com.kaleblangley.haikalat.core.device.RenderDevice;

import java.util.function.Consumer;

/** The active view and submission boundary exposed to a native renderer. */
public interface NativeView {
    boolean canOwnStage();
    long frameId();
    long frameReloadGeneration();
    long framePipelineGeneration();
    BorrowedTarget mainTarget();
    /** Diagnostic counters since this world's installation. No GPU wait is implied by any field. */
    record Boundaries(long callbacks, long forcedSubmits, long submissions, long playbackNs, long handoffNs) {}
    Boundaries boundaries();

    void recordNative(RenderDevice device, Runnable restoreBoundary, Consumer<CommandBuffer> recorder);
    void recordTranslated(RenderDevice device, Runnable restoreBoundary, Consumer<CommandBuffer> recorder);
    void submit();
}
