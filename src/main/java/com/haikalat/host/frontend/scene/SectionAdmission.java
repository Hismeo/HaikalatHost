package com.haikalat.host.frontend.scene;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.function.ToLongFunction;

/**
 * Render-thread admission for vanilla's asynchronous rebuild list. No mesh, section, or
 * future is retained. Only admitted sections reach schedule() and setNotDirty().
 */
public final class SectionAdmission {
    /** Player edits and foreign sections bypass the window. Outside Minecraft's coordinate range. */
    public static final long EXEMPT = Long.MIN_VALUE;
    private final int limit;
    private final byte[] scores;
    private final int[] slots = new int[10];
    private int cursor, pending;
    private long admitted, bypasses, deferred;
    private int peakBatch, peakUpload, peakPending;

    public SectionAdmission(int limit) {
        if (limit < 1 || limit > 128) throw new IllegalArgumentException("Invalid section quota: " + limit);
        this.limit = limit;
        scores = new byte[Math.max(32, limit * 4)];
    }

    public static long column(int sectionX, int sectionZ) {
        return (long) sectionX << 32 | Integer.toUnsignedLong(sectionZ);
    }

    // Vanilla RenderRegionCache snapshots a 3x3 neighborhood of *entire* columns.
    // Ranking by shared columns reduces copies within this frame, without ever
    // extending the lifetime of a mutable region cache to the next frame.
    static int overlap(long a, long b) {
        if (a == EXEMPT || b == EXEMPT) return 0;
        int dx = Math.abs((int) (a >> 32) - (int) (b >> 32));
        int dz = Math.abs((int) a - (int) b);
        return Math.max(0, 3 - dx) * Math.max(0, 3 - dz);
    }

    /** Compact the fresh, private async list in place, preserving dispatch order. */
    public <T> void select(ArrayList<T> candidates, int batchQueue, int uploadQueue, ToLongFunction<T> location) {
        // Queue sizes are observations, not ownership. Always permit forward progress.
        int allowance = Math.clamp(2L * limit - batchQueue - uploadQueue, 1, limit);
        peakBatch = Math.max(peakBatch, batchQueue);
        peakUpload = Math.max(peakUpload, uploadQueue);
        int size = candidates.size();
        if (size <= allowance) {
            admitted += size;
            pending = cursor = 0;
            return;
        }
        // Always admit one anchor. When the front stays dirty, rotate it through
        // the entire set. Bound locality lookahead so distant work cannot jump the queue.
        int anchor = size <= pending || cursor >= size ? 0 : cursor;
        long origin = location.applyAsLong(candidates.get(anchor));
        int window = Math.min(size, scores.length);
        int from = Math.min(anchor, size - window);
        Arrays.fill(slots, 0);
        for (int i = 0; i < window; i++) {
            int index = from + i;
            long column = index == anchor ? origin : location.applyAsLong(candidates.get(index));
            int score = column == EXEMPT ? -1 : overlap(origin, column);
            scores[i] = (byte) score;
            if (score >= 0 && index != anchor) slots[score]++;
        }
        int remaining = origin == EXEMPT ? allowance : allowance - 1;
        for (int score = slots.length - 1; score >= 0; score--) {
            slots[score] = Math.min(remaining, slots[score]);
            remaining -= slots[score];
        }
        int kept = 0, exempt = 0;
        for (int i = 0; i < size; i++) {
            T section = candidates.get(i);
            if (i < from || i >= from + window) {
                if (location.applyAsLong(section) != EXEMPT) continue;
                exempt++;
            } else {
                int score = scores[i - from];
                if (score < 0) exempt++;
                else if (i != anchor && slots[score]-- <= 0) continue;
            }
            if (i != kept) candidates.set(kept, section);
            kept++;
        }
        for (int i = size - 1; i >= kept; i--) candidates.remove(i);
        pending = size - kept;
        cursor = pending == 0 ? 0 : anchor + 1;
        admitted += kept;
        bypasses += exempt;
        deferred += pending;
        peakPending = Math.max(peakPending, pending);
    }

    public boolean hasDeferred() { return pending != 0; }

    public String summary() {
        return "limit=" + limit + " admitted=" + admitted + " bypasses=" + bypasses + " deferred_visits=" + deferred
                + " peak_pending=" + peakPending + " pending=" + pending
                + " peak_batch_queue=" + peakBatch + " peak_upload_queue=" + peakUpload;
    }
}
