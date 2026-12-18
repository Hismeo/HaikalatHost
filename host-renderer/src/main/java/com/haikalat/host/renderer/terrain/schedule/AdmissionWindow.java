package com.haikalat.host.renderer.terrain.schedule;

import com.kaleblangley.haikalat.gpu.transfer.UploadBudget;

/** Predict the next dispatch opportunity. Each worker can have four CPU jobs and two pending results. */
final class AdmissionWindow {
    private long previous;
    private double interval = 3_000_000;

    int baseLimit(int workers) {
        return Math.clamp(workers * 2, 8, 32);
    }

    /** When the previous results have drained, allow the workers to fill the next
     * upload batch. Keep the two-wave limit if the uploader is already saturated. */
    int captureLimit(int workers, UploadBudget budget, double meshBytes, boolean saturated) {
        int base = baseLimit(workers);
        if (saturated) return base;
        int byBytes = (int)(budget.maxBytes() / Math.max(1.0, meshBytes));
        int ceiling = Math.clamp(workers * 4, base, 32);
        return Math.clamp(Math.min(budget.maxRequests(), byBytes), base, ceiling);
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
