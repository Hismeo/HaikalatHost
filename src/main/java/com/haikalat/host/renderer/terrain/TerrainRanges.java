package com.haikalat.host.renderer.terrain;

import com.kaleblangley.haikalat.gpu.memory.BufferArena;

import java.util.ArrayList;
import java.util.LinkedHashSet;

/** One registry for every vertex lease in a world. Only Core allocates and merges physical ranges. */
final class TerrainRanges {
    private static final int MAX_INSPECTED = 8192;
    private static final int MAX_EVICTED = 512;
    private static final int MAX_MIGRATIONS = 32;
    private static final int MIGRATION_UNITS = (4 << 20) / TerrainGeometry.STRIDE;
    @FunctionalInterface interface Growth { boolean create(int block, int units); }
    @FunctionalInterface interface Relocation {
        int copy(int sourceBlock, int offset, int destBlock, int start, int units);
    }
    private static final class Block {
        final BufferArena ranges;
        int smallestMiss = Integer.MAX_VALUE;

        Block(int units) { ranges = new BufferArena(units); }

        BufferArena.Allocation reserve(int units) {
            if (units >= smallestMiss) return null;
            var allocation = ranges.tryAllocate(units);
            if (allocation == null) smallestMiss = units;
            return allocation;
        }
    }
    private final Block[] blocks;
    private final int limit, increment;
    private final Growth growth;
    private final LayerBudget budget;
    private final Slot[][] victims;
    private final int[] counts = new int[5];
    private long scans, inspected;
    private int capacity, blockCount = 1;
    private int preferred;
    private final boolean relocate;
    private int moveCursor, toInspect, movedPending, movedInFlight;
    private long moves, movedUnits, movesComplete;
    private boolean growthFailed;
    private long boundary;
    private final ArrayList<Slot> live = new ArrayList<>();
    private final LinkedHashSet<Slot> reset = new LinkedHashSet<>();
    private ArrayList<BufferArena.Allocation> pending = new ArrayList<>();
    private int cursor, pendingUnits, retiringUnits;
    private int smallestMiss = Integer.MAX_VALUE, shortage;
    private long evictions, failedSearches, nextSweep;
    private boolean pressure;
    private int directLive, directPeak, directPending, directInFlight;
    private long directRetired, migrations, migrationBytes;

    TerrainRanges(int capacity) {
        this(capacity, capacity, capacity, 0, null);
    }

    TerrainRanges(int capacity, int limit, int increment, int layers, Growth growth) {
        this(capacity, limit, increment, layers, growth, ArenaLayout.FIRST_FIT);
    }

    TerrainRanges(int capacity, int limit, int increment, int layers, Growth growth, int preferred) {
        if (capacity < 1 || limit < capacity || increment <= 0 || limit > capacity && growth == null
                || preferred < ArenaLayout.RELOCATE || preferred >= layers || layers == 0 && preferred != ArenaLayout.FIRST_FIT)
            throw new IllegalArgumentException("Invalid range layout");
        this.capacity = capacity;
        this.limit = limit;
        this.increment = increment;
        this.growth = growth;
        this.preferred = preferred;
        relocate = preferred == ArenaLayout.RELOCATE;
        budget = layers > 0 ? new LayerBudget(capacity, limit, layers) : null;
        victims = budget == null ? null : new Slot[counts.length][MAX_EVICTED];
        blocks = new Block[1 + Math.ceilDiv(limit - capacity, increment)];
        blocks[0] = new Block(capacity);
    }

    long evictions() { return evictions; }
    long failedSearches() { return failedSearches; }
    boolean hasPending() { return !pending.isEmpty(); }
    int blockCount() { return blockCount; }
    int capacity() { return capacity; }
    LayerBudget budget() { return budget; }

    BufferArena.Snapshot snapshot() {
        if (blockCount == 1) return blocks[0].ranges.snapshot();
        long allocated = 0;
        int largest = 0, freeRanges = 0, active = 0;
        for (int i = 0; i < blockCount; i++) {
            var stats = blocks[i].ranges.snapshot();
            allocated += stats.allocatedUnits();
            largest = Math.max(largest, stats.largestFreeRange());
            freeRanges += stats.freeRangeCount();
            active += stats.activeAllocationCount();
        }
        long free = capacity - allocated;
        return new BufferArena.Snapshot(capacity, allocated, free, largest, freeRanges, active,
                free == 0 ? 0 : (free - largest) / (double) free);
    }
    int directLive() { return directLive; }
    int directPending() { return directPending + directInFlight; }
    long directRetired() { return directRetired; }

    String directCounters() {
        return " directLiveBytes=" + (long) directLive * TerrainGeometry.STRIDE
                + " directPeakBytes=" + (long) directPeak * TerrainGeometry.STRIDE
                + " directPendingBytes=" + (long) directPending() * TerrainGeometry.STRIDE
                + " directRetiredBytes=" + directRetired * TerrainGeometry.STRIDE
                + " migrations=" + migrations + " migrationBytes=" + migrationBytes
                + " vertexBlocks=" + blockCount + " vertexStorageBytes=" + (long) capacity * TerrainGeometry.STRIDE
                + " growthFailures=" + (growthFailed ? 1 : 0)
                + " relocations=" + moves + " relocatedBytes=" + movedUnits * TerrainGeometry.STRIDE
                + " relocationPendingBytes=" + (long) (movedPending + movedInFlight) * TerrainGeometry.STRIDE
                + " relocationRetiredBytes=" + movesComplete * TerrainGeometry.STRIDE
                + " layerScans=" + scans + " inspectedSlots=" + inspected
                + " layerDenials=" + (budget == null ? 0 : budget.rejected())
                + " peakDemandBytes=" + (budget == null ? 0 : budget.peakDemand() * TerrainGeometry.STRIDE);
    }

    /** Replaying a complete layer keeps its last scan alive without walking its slots again. */
    static final class Visibility {
        private long lastVisit, scan, epoch, previousScan = -1, previousVisit;

        long epoch() { return epoch; }

        void visit(long frame, boolean replay) {
            if (!replay && scan != frame) {
                previousScan = scan;
                previousVisit = lastVisit;
                scan = frame;
            }
            lastVisit = frame;
        }

        private long visibleAt(long seen) {
            return seen == scan ? lastVisit : seen == previousScan ? previousVisit : seen;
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
        private final int units, block;
        private final long created;
        private boolean obsolete;
        private int position;
        private Visibility layer;
        private long seen;
        private TerrainGeometry.VertexBinding binding;
        private int buffer;

        private Slot(TerrainGeometry geometry, BufferArena.Allocation allocation, long revision,
                     int units, Visibility layer, int block) {
            this.geometry = geometry;
            this.allocation = allocation;
            this.revision = revision;
            this.units = units;
            this.block = block;
            created = boundary;
            position = live.size();
            // Direct uploads may precede the first visible scan by many frames.
            if (layer != null) touch(layer);
        }

        int offset() { return allocation.offset(); }
        int block() { return block; }
        int units() { return units; }
        long revision() { return revision; }
        boolean virtual() { return binding != null; }
        boolean recoverable() { return binding == null; }
        long lastVisible() { return layer == null ? -1 : layer.visibleAt(seen); }

        void bind(TerrainGeometry owner, int buffer, TerrainGeometry.VertexBinding binding) {
            if (position < 0 || virtual() || geometry != owner || revision != owner.revision())
                throw new IllegalStateException("Invalid virtual terrain range");
            binding.bind(buffer, (long) offset() * TerrainGeometry.STRIDE);
            this.buffer = buffer;
            this.binding = binding;
            directLive += units;
            directPeak = Math.max(directPeak, directLive);
        }

        void materialize() {
            int bytes = units * TerrainGeometry.STRIDE;
            binding.materialize(buffer, (long) offset() * TerrainGeometry.STRIDE, bytes);
            // A failed conversion leaves the VAO's old range pinned, including on teardown.
            migrations++;
            migrationBytes += bytes;
            retire();
        }

        private void touch(Visibility layer) {
            if (this.layer != null && this.layer != layer) this.layer.release(seen);
            this.layer = layer;
            seen = layer.scan;
        }

        boolean use(TerrainRanges pool, long revision, Visibility layer) {
            if (pool != TerrainRanges.this || this.revision != revision || position < 0
                    || (virtual() && geometry.revision() != revision)) {
                if (!virtual()) retire();
                return false;
            }
            touch(layer);
            return true;
        }

        void forgetDraws() {
            if (layer != null) layer.release(seen);
            layer = null;
        }

        void markReset() {
            obsolete = true;
            if (budget != null || reset.add(this)) nextSweep = 0;
        }

        private void detach() {
            forgetDraws();
            if (geometry.slot == this) geometry.slot = null;
            if (geometry.indexSlot == this) geometry.indexSlot = null;
            if (budget != null) budget.release(geometry.layer().ordinal(), units);
            position = -1;
        }

        void retire() {
            if (position < 0) return;
            if (virtual()) {
                if (budget == null) reset.remove(this);
                directLive -= units;
                directPending += units;
                binding = null;
            }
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
        if (units <= 0) throw new IllegalArgumentException("Empty range");
        int owner = geometry.layer().ordinal();
        if (budget != null && !budget.allows(owner, units, layer == null)) {
            // A denied speculative request can still obtain a visible mirror later.
            if (layer != null) requestSpace(units);
            return null;
        }
        // Between confirmed returns the largest contiguous free segment can only shrink.
        // Never scan the entire fragmented tree again for an already impossible request.
        if (units >= smallestMiss) {
            requestSpace(units);
            return null;
        }
        // A named layer opens its preferred block on first use. Auto waits until
        // actual pressure and then chooses the largest resident layer once, to avoid oscillation.
        if (blockCount == 1 && preferred == owner) grow(units);
        for (int j = 0; j < blockCount; j++) {
            int i = preferred == owner ? (j + 1 == blockCount ? 0 : j + 1) : j;
            var allocation = blocks[i].reserve(units);
            if (allocation != null) return register(geometry, allocation, revision, units, layer, i);
        }
        if (grow(units)) {
            int id = blockCount - 1;
            return register(geometry, blocks[id].reserve(units), revision, units, layer, id);
        }
        failedSearches++;
        smallestMiss = units;
        requestSpace(units);
        return null;
    }

    private boolean grow(int units) {
        // Never move live offsets or invalidate an existing VAO in order to grow.
        int size = Math.min(limit - capacity, Math.max(increment, units));
        if (!growthFailed && size >= units) {
            var fresh = new Block(size);
            if (growth.create(blockCount, size)) {
                if (preferred <= ArenaLayout.ON_GROWTH) preferred = budget.largestResidentLayer();
                if (relocate) toInspect = live.size();
                blocks[blockCount++] = fresh;
                capacity += size;
                return true;
            }
            growthFailed = true;
        }
        return false;
    }

    private Slot register(TerrainGeometry geometry, BufferArena.Allocation allocation, long revision,
                          int units, Visibility layer, int block) {
        Slot slot = new Slot(geometry, allocation, revision, units, layer, block);
        live.add(slot);
        if (budget != null) budget.acquire(geometry.layer().ordinal(), units);
        if (relocate && blockCount > 1 && misplaced(slot)) toInspect = live.size();
        return slot;
    }

    private boolean misplaced(Slot slot) {
        return (slot.geometry.layer().ordinal() == preferred) == (slot.block == 0);
    }

    /** Move only between already committed blocks, never reorder the draw list.
     * The source joins the next completion batch even for a previously invisible mesh. */
    void rebalance(Relocation relocation) {
        if (toInspect <= 0 || pressure || live.isEmpty()) return;
        int copied = 0, moved = 0;
        int count = Math.min(Math.min(toInspect, live.size()), 1024);
        for (int n = 0; n < count && moved < MAX_MIGRATIONS; n++) {
            if (moveCursor >= live.size()) moveCursor = 0;
            Slot old = live.get(moveCursor);
            if (misplaced(old) && !old.obsolete && old.geometry.slot == old
                    && old.geometry.vertices() != 0 && old.revision == old.geometry.revision()) {
                if (moved > 0 && copied + old.units > MIGRATION_UNITS) break;
                int first = old.block == 0 ? 1 : 0;
                int end = old.block == 0 ? blockCount : 1;
                for (int i = first; i < end; i++) {
                    var reserved = blocks[i].reserve(old.units);
                    if (reserved == null) continue;
                    Slot replacement = register(old.geometry, reserved, old.revision, old.units, null, i);
                    transfer(old, replacement, relocation);
                    copied += old.units;
                    moved++;
                    break;
                }
            }
            moveCursor++;
            toInspect--;
        }
    }

    private void transfer(Slot old, Slot next, Relocation copy) {
        boolean bindingStarted = false;
        try {
            int id = copy.copy(old.block, old.offset(), next.block, next.offset(), next.units);
            if (old.virtual()) {
                bindingStarted = true;
                old.binding.bind(id, (long) next.offset() * TerrainGeometry.STRIDE);
                next.binding = old.binding;
                next.buffer = id;
                old.binding = null; // transfer ownership, directLive and directBytes are unchanged
            }
        } catch (RuntimeException | Error failure) {
            // Leave both ranges pinned if even the original VAO cannot be restored.
            if (bindingStarted) old.binding.bind(old.buffer, (long) old.offset() * TerrainGeometry.STRIDE);
            next.retire();
            throw failure;
        }
        next.layer = old.layer;
        next.seen = old.seen;
        next.geometry.slot = next;
        old.retire(); // invalidates the complete layer's replay epoch
        moves++;
        movedUnits += next.units;
        movedPending += next.units;
    }

    private void requestSpace(int units) {
        pressure = true;
        shortage = Math.max(shortage, units);
    }

    /** Only at a frame boundary. Never evict an input of the preceding view, including replays. */
    private void relievePressure(long frame) {
        if (!pressure) return;
        pressure = false;
        if (frame < nextSweep) return;
        int target = Math.max(shortage, capacity / 16);
        shortage = 0;
        if (budget != null) {
            reclaim(frame, target);
            return;
        }
        int evicted = 0;
        // Prefer reset sections over active meshes. Their vanilla VAOs may still
        // draw, so restore independent storage before retiring the arena lease.
        while (!reset.isEmpty() && evicted < MAX_EVICTED && retiringUnits + pendingUnits < target) {
            reset.getFirst().materialize();
            evicted++;
        }
        int limit = Math.min(live.size(), MAX_INSPECTED);
        for (int i = 0; i < limit && evicted < MAX_EVICTED && retiringUnits + pendingUnits < target; i++) {
            if (cursor >= live.size()) cursor = 0;
            Slot slot = live.get(cursor);
            // A virtual range is the sole store for the original VAO, even off screen.
            if (slot.virtual() || (slot.layer != null && slot.layer.lastVisit == frame && slot.seen == slot.layer.scan)) {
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

    /** Retain the last complete visible set, including replay-only frames. Select cheap
     * recoverable views first. An active private name is restored before relinquishing
     * its authoritative range, so a later visible request can mirror the private bytes. */
    private void reclaim(long frame, int target) {
        if (retiringUnits + pendingUnits >= target) return;
        int count = Math.min(live.size(), MAX_INSPECTED);
        scans++;
        inspected += count;
        int removed = 0, migrated = 0, copied = 0;
        try {
            // Snapshot references before swap-removal. One bounded scan, no per-sweep lists.
            for (int n = 0; n < count; n++) {
                if (cursor >= live.size()) cursor = 0;
                Slot slot = live.get(cursor++);
                long last = slot.lastVisible();
                if (last >= frame || slot.virtual() && !slot.obsolete
                        && (frame - Math.max(last, slot.created) < 2
                        || slot.geometry.vertices() == 0 || slot.revision() != slot.geometry.revision())) continue;
                int layer = slot.geometry.layer().ordinal();
                boolean over = budget.live(layer) > budget.target(layer);
                int priority = slot.recoverable() ? (over ? 0 : 1) : slot.obsolete ? 2 : (over ? 3 : 4);
                if (counts[priority] < MAX_EVICTED) victims[priority][counts[priority]++] = slot;
            }
            selection:
            for (int p = 0; p < counts.length; p++) {
                for (int n = 0; n < counts[p]; n++) {
                    if (removed >= MAX_EVICTED || retiringUnits + pendingUnits >= target) break selection;
                    Slot slot = victims[p][n];
                    if (slot.virtual()) {
                        if (migrated >= MAX_MIGRATIONS || (migrated > 0 && copied + slot.units > MIGRATION_UNITS))
                            break selection;
                        slot.materialize();
                        copied += slot.units;
                        migrated++;
                    } else {
                        slot.retire();
                    }
                    removed++;
                }
            }
        } finally {
            for (int p = 0; p < counts.length; p++) {
                java.util.Arrays.fill(victims[p], 0, counts[p], null);
                counts[p] = 0;
            }
            evictions += removed;
        }
        if (removed == 0 && count == live.size()) nextSweep = frame + 4;
    }

    /** Return the physical allocations only from the Core retirement queue's completion callback. */
    AutoCloseable drain(long previousFrame) {
        boundary = previousFrame;
        if (budget != null) budget.nextFrame();
        relievePressure(previousFrame);
        if (pending.isEmpty()) return null;
        var allocations = pending;
        int units = pendingUnits;
        int direct = directPending;
        int moved = movedPending;
        movedInFlight += moved;
        movedPending = 0;
        directInFlight += direct;
        directPending = 0;
        retiringUnits += units;
        pending = new ArrayList<>();
        pendingUnits = 0;
        return () -> {
            for (var allocation : allocations) allocation.close();
            retiringUnits -= units;
            directInFlight -= direct;
            directRetired += direct;
            movedInFlight -= moved;
            movesComplete += moved;
            // A miss from before this return no longer describes free space.
            // Never sweep with the reset Integer.MAX_VALUE miss threshold.
            pressure = false;
            shortage = 0;
            smallestMiss = Integer.MAX_VALUE;
            for (int b = 0; b < blockCount; b++) blocks[b].smallestMiss = Integer.MAX_VALUE;
            nextSweep = 0;
        };
    }

    /** Reverse iteration handles the swap-remove performed by invalidate(). */
    void materializeAll() {
        for (int i = live.size() - 1; i >= 0; i--) {
            var slot = live.get(i);
            if (slot.virtual()) slot.geometry.invalidate();
        }
    }

    /** The entire backing storage is about to be deleted after the final checkpoint. */
    void detachAll() {
        if (directLive != 0 || directInFlight != 0 || movedInFlight != 0)
            throw new IllegalStateException("Terrain VBO still in use");
        movesComplete += movedPending;
        movedPending = 0;
        directRetired += directPending;
        directPending = 0;
        for (Slot slot : live) {
            slot.detach();
            slot.allocation.close();
        }
        for (var allocation : pending) allocation.close();
        pendingUnits = 0;
        live.clear();
        pending.clear();
    }
}
