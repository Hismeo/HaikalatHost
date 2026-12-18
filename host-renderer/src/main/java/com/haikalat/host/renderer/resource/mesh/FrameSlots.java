package com.haikalat.host.renderer.resource.mesh;

import com.haikalat.host.renderer.diagnostics.FrameTrace;
import com.haikalat.host.renderer.diagnostics.StreamStats;
import com.kaleblangley.haikalat.gpu.memory.FrameRingLayout;
import com.kaleblangley.haikalat.gpu.sync.SlotCompletionTracker;

/**
 * Two physical ranges. A strict ring waits for the previous writer to a slot. With
 * lookahead, at most one extra frame can use an untouched part of the same mapping.
 * No GPU fence is discarded until its own work signals completion.
 */
final class FrameSlots<F> implements AutoCloseable {
    private static final long TIMEOUT_NS = 5_000_000_000L;
    private final FrameRingLayout layout;
    private final SlotCompletionTracker<F> completions;
    private final StreamStats stats;
    private final FrameTrace trace;
    private final int[] owner;
    private final long[] starts, ends;
    private int slot = 1, next, busy;
    private long base, cursor, limit;
    private boolean active, closed, failed;

    FrameSlots(int payload, SlotCompletionTracker<F> completions, StreamStats stats, FrameTrace trace,
               boolean lookahead) {
        layout = new FrameRingLayout(payload, 2, 256);
        this.completions = completions;
        this.stats = stats;
        this.trace = trace;
        owner = new int[lookahead ? 3 : 2];
        java.util.Arrays.fill(owner,-1);
        starts = new long[owner.length];
        ends = new long[owner.length];
    }

    long capacity() { return layout.storageBytes(); }

    void begin() {
        if (closed || failed || active) throw new IllegalStateException("Cannot start a frame in the current slot state");
        slot ^= 1;
        cursor = 0;
        active = true;
    }

    /** Negative means use independent orphaned storage for this batch. Never wrap over earlier work. */
    long allocate(int bytes) {
        if (!active || bytes <= 0) throw new IllegalStateException("Allocation outside a frame or empty allocation");
        if (bytes > layout.payloadBytes()) return spill(bytes);
        if (cursor == 0) reserve(bytes);
        long start = aligned(cursor);
        long end = start + bytes;
        if (end > limit) return spill(bytes);
        cursor = end;
        stats.writes++;
        stats.bytes += bytes;
        stats.peak = Math.max(stats.peak, end-base);
        trace.slot("offset",slot,start);
        return layout.slotOffsetBytes(slot) + start;
    }

    private static long aligned(long offset) { return (offset + 63L) & -64L; }

    private long spill(int bytes) {
        stats.spills++;
        stats.spillBytes += bytes;
        trace.slot("spillBytes",slot,bytes);
        return -1;
    }

    private void reserve(int bytes) {
        // Bound queue depth even if the driver never throttles swaps or the world skips frames.
        retire(next, true);
        int other = -1;
        for (int i=0; i<owner.length; i++) {
            if (owner[i] == slot && !retire(i,owner.length == 2 || other >= 0)) other=i;
        }
        long first = 0, end = layout.payloadBytes();
        if (other >= 0) {
            long left = starts[other], right = end - aligned(ends[other]);
            if (Math.max(left,right) < bytes) retire(other,true);
            else {
                if (left >= right) end = left;
                else first = aligned(ends[other]);
                stats.shared++;
                trace.slot("reservedOffset",slot,first);
            }
        }
        base = cursor = first;
        limit = end;
        if (slot == 0) stats.slotA++;
        else stats.slotB++;
    }

    private boolean retire(int i, boolean block) {
        int index = owner[i];
        if (index < 0) return true;
        if (!completions.awaitReusable(i,0)) {
            if (!block) return false;
            long start = System.nanoTime();
            stats.waits++;
            boolean ready = completions.awaitReusable(i,TIMEOUT_NS);
            long wait = System.nanoTime() - start;
            stats.waitNs += wait;
            trace.slot("waitNs",index,wait);
            if (!ready) {
                stats.timeouts++;
                throw new IllegalStateException("Timed out reusing GPU slot " + index);
            }
        }
        busy--;
        owner[i] = -1;
        trace.slot("completed",index,++stats.completed);
        return true;
    }

    void end() {
        if (!active) return;
        active = false;
        if (cursor == 0) return;
        // Failure to insert the fence is fatal for this storage. It must never be reused.
        failed = true;
        completions.capture(next);
        owner[next] = slot;
        starts[next] = base;
        ends[next] = cursor;
        if (++next == owner.length) next = 0;
        stats.pendingPeak = Math.max(stats.pendingPeak,++busy);
        failed = false;
        trace.slot("fence",slot,++stats.issued);
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        try {
            end();
            for (int i=0; i<owner.length; i++) retire(i,true);
        } finally {
            for (int i=0; i<owner.length; i++) completions.discard(i);
        }
    }
}
