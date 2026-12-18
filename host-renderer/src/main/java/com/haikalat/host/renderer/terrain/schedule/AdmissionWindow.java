package com.haikalat.host.renderer.terrain.schedule;

/** Predict the next dispatch opportunity. Each worker can have four CPU jobs and two pending results. */
final class AdmissionWindow {
    private long previous;
    private double interval = 3_000_000;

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
