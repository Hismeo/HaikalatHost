package com.haikalat.host.runtime;

import com.kaleblangley.haikalat.core.command.CommandBuffer;
import com.kaleblangley.haikalat.core.device.RenderDevice;

/** A boundary-specific restoration must reestablish both GL and any Blaze3D state it changed. */
final class ExternalGateway {
    private ExternalGateway() {}

    static final class Metrics {
        long callbacks, forcedSubmits, submissions, playbackNs, handoffNs;

        void reset() { callbacks = forcedSubmits = submissions = playbackNs = handoffNs = 0; }
    }

    static void submit(RenderDevice device, CommandBuffer commands, Runnable restoreBoundary, Metrics metrics) {
        Throwable primary = null;
        long entry = metrics == null ? 0 : System.nanoTime();
        long start = 0;
        try {
            device.invalidateState();
            if (metrics != null) start = System.nanoTime();
            device.execute(commands);
        } catch (RuntimeException | Error failure) {
            primary = failure;
            throw failure;
        } finally {
            long end = metrics == null ? 0 : System.nanoTime();
            try {
                restoreBoundary.run();
            } catch (RuntimeException | Error failure) {
                if (primary == null) {
                    primary = failure;
                    throw failure;
                }
                if (primary != failure) primary.addSuppressed(failure);
            } finally {
                try {
                    device.invalidateState();
                } catch (RuntimeException | Error failure) {
                    if (primary == null) throw failure;
                    if (primary != failure) primary.addSuppressed(failure);
                }
                if (metrics != null && primary == null) {
                    metrics.submissions++;
                    metrics.playbackNs += end - start;
                    metrics.handoffNs += (start - entry) + (System.nanoTime() - end);
                }
            }
        }
    }
}
