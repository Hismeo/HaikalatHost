package com.haikalat.host.renderer.terrain.schedule;

import com.kaleblangley.haikalat.gpu.transfer.UploadBudget;

/** Predict the next dispatch opportunity. Each worker can have four CPU jobs and two pending results. */
final class AdmissionWindow {
    // Keep the first distant mesh pending for the normal column delivery.
    // Two game ticks bound the wait when a remote server sends a narrower view.
    private static final long EDGE_WAIT_NS = 100_000_000L;
    private int columnX, columnZ;
    private long previous, crossing;
    private double interval = 3_000_000;

    int baseLimit(int workers) {
        return Math.clamp(workers * 2, 8, 32);
    }

    int captureLimit(int workers, UploadBudget budget, double meshBytes, boolean saturated) {
        return captureLimit(workers,budget,meshBytes,saturated,0);
    }

    /** Ready first meshes may start while the current upload batch is still being built.
     * Bound the lookahead to one more batch and stop it as soon as results back up. */
    int captureLimit(int workers, UploadBudget budget, double meshBytes, boolean saturated, int readyHoles) {
        int base = baseLimit(workers);
        if (saturated) return base;
        int byBytes = (int)(budget.maxBytes() / Math.max(1.0, meshBytes));
        int ceiling = Math.clamp(workers * 4, base, 32);
        int batch = Math.min(budget.maxRequests(), byBytes);
        if (readyHoles > batch && batch < ceiling) batch = Math.min(readyHoles, batch * 2);
        return Math.clamp(batch, base, ceiling);
    }

    /** Only a one-column step can expose a new strip before the server sends its neighbors. */
    void frame(long start, int x, int z) {
        if (x != columnX || z != columnZ) {
            boolean step = Math.max(Math.abs(x - columnX), Math.abs(z - columnZ)) == 1;
            crossing = previous != 0 && step ? start : 0;
            columnX = x;
            columnZ = z;
        }
        frame(start);
    }

    /** Give an incomplete strip one short wait. Another step never renews
     * the wait of an older ticket. Zero means to capture immediately. */
    long edgeDeadline(long first) {
        if (crossing == 0 || first == 0) return 0;
        long deadline = (first - crossing < 0 ? first : crossing) + EDGE_WAIT_NS;
        return deadline - previous > 0 ? deadline : 0;
    }

    void frame(long start) {
        long elapsed = start-previous;
        if (previous!=0 && elapsed>0 && elapsed<50_000_000L) {
            interval += (Math.clamp(elapsed,2_000_000L,6_000_000L) - interval) * .25;
        }
        previous = start;
    }

    int available(int workers, double cost, int pending) {
        return available(workers,cost,pending,0);
    }

    int available(int workers, double cost, int pending, int finished) {
        int target = Math.clamp((int)Math.ceil(workers*interval/Math.max(1,cost)),workers,workers*4);
        // Finished snapshots consume memory but no worker time. Even under
        // sustained upload pressure never retain more than six per worker.
        int free = Math.min(finished,2*workers);
        return Math.max(0,target-(pending-free));
    }
}
