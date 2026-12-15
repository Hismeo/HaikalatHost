package com.haikalat.host.renderer.terrain;

import com.kaleblangley.haikalat.gpu.memory.BufferArena;

import java.util.ArrayList;

/** Minecraft mirror admission and pressure policy. Core still allocates and merges every range. */
final class TerrainRanges {
    private static final int MAX_INSPECTED = 8192;
    private static final int MAX_EVICTED = 512;
    private final BufferArena ranges;
    private final ArrayList<Slot> live = new ArrayList<>();
    private ArrayList<BufferArena.Allocation> pending = new ArrayList<>();
    private int cursor, pendingUnits, retiringUnits;
    private int smallestMiss = Integer.MAX_VALUE;
    private long evictions, failedSearches, nextSweep;
    private boolean pressure;

    TerrainRanges(int capacity) {
        ranges = new BufferArena(capacity);
    }

    long evictions() { return evictions; }
    long failedSearches() { return failedSearches; }
    boolean hasPending() { return !pending.isEmpty(); }
    BufferArena.Snapshot snapshot() { return ranges.snapshot(); }

    /** Replaying a complete layer keeps its last scan alive without walking its slots again. */
    static final class Visibility {
        private long lastVisit, scan, epoch;

        long epoch() { return epoch; }

        void visit(long frame, boolean replay) {
            lastVisit = frame;
            if (!replay) scan = frame;
        }

        private void release(long seen) {
            // No other layer (or an older, no longer replayable scan) can reference
            // this range. In particular, re-sorting water need not re-encode Solid.
            if (seen == scan) epoch++;
        }
    }

    final class Slot {
        private final TerrainGeometry geometry;
        private final BufferArena.Allocation allocation;
        private final long revision;
        private final int units;
        private int position;
        private Visibility layer;
        private long seen;

        private Slot(TerrainGeometry geometry, BufferArena.Allocation allocation, long revision,
                     int units, Visibility layer) {
            this.geometry = geometry;
            this.allocation = allocation;
            this.revision = revision;
            this.units = units;
            position = live.size();
            touch(layer);
        }

        int offset() { return allocation.offset(); }
        int units() { return units; }

        private void touch(Visibility layer) {
            if (this.layer != null && this.layer != layer) this.layer.release(seen);
            this.layer = layer;
            seen = layer.scan;
        }

        boolean use(TerrainRanges pool, long revision, Visibility layer) {
            if (pool != TerrainRanges.this || this.revision != revision || position < 0) {
                retire();
                return false;
            }
            touch(layer);
            return true;
        }

        private void detach() {
            layer.release(seen);
            if (geometry.slot == this) geometry.slot = null;
            if (geometry.indexSlot == this) geometry.indexSlot = null;
            position = -1;
        }

        void retire() {
            if (position < 0) return;
            Slot tail = live.removeLast();
            if (tail != this) {
                live.set(position, tail);
                tail.position = position;
            }
            detach();
            pending.add(allocation);
            pendingUnits += units;
        }
    }

    Slot allocate(TerrainGeometry geometry, int units, long revision, Visibility layer) {
        // Between confirmed returns the largest contiguous free segment can only shrink.
        // Never scan the entire fragmented tree again for an already impossible request.
        if (units >= smallestMiss) {
            pressure = true;
            return null;
        }
        BufferArena.Allocation allocation = ranges.tryAllocate(units);
        if (allocation == null) {
            failedSearches++;
            smallestMiss = units;
            pressure = true;
            return null;
        }
        Slot slot = new Slot(geometry, allocation, revision, units, layer);
        live.add(slot);
        return slot;
    }

    /** Only at a frame boundary. Never evict an input of the preceding view, including replays. */
    private void relievePressure(long frame) {
        if (!pressure) return;
        pressure = false;
        if (frame < nextSweep) return;
        int target = Math.max(smallestMiss, ranges.capacity() / 16);
        int limit = Math.min(live.size(), MAX_INSPECTED);
        int evicted = 0;
        for (int i = 0; i < limit && evicted < MAX_EVICTED && retiringUnits + pendingUnits < target; i++) {
            if (cursor >= live.size()) cursor = 0;
            Slot slot = live.get(cursor);
            if (slot.layer.lastVisit == frame && slot.seen == slot.layer.scan) {
                cursor++;
            } else {
                slot.retire(); // swap-remove: inspect the moved slot next
                evicted++;
            }
        }
        evictions += evicted;
        // A genuinely overfull visible set must not cause a full scan on every static frame.
        if (evicted == 0 && limit == live.size()) nextSweep = frame + 16;
    }

    /** Return the physical allocations only from the Core retirement queue's completion callback. */
    AutoCloseable drain(long previousFrame) {
        relievePressure(previousFrame);
        if (pending.isEmpty()) return null;
        var allocations = pending;
        int units = pendingUnits;
        retiringUnits += units;
        pending = new ArrayList<>();
        pendingUnits = 0;
        return () -> {
            for (var allocation : allocations) allocation.close();
            retiringUnits -= units;
            smallestMiss = Integer.MAX_VALUE;
            nextSweep = 0;
        };
    }

    /** The entire backing storage is about to be deleted after the final checkpoint. */
    void detachAll() {
        for (Slot slot : live) slot.detach();
        live.clear();
        pending.clear();
    }
}
