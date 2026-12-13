package com.haikalat.host.renderer.terrain;

import com.kaleblangley.haikalat.backend.buffer.GlBuffer;
import com.kaleblangley.haikalat.backend.sync.GpuFence;
import com.kaleblangley.haikalat.gpu.memory.BufferArena;
import com.kaleblangley.haikalat.gpu.resource.ResourceRetirementQueue;
import com.kaleblangley.haikalat.gpu.transfer.UploadBudget;

import static org.lwjgl.opengl.GL45C.*;

/** Bounded mirrors with a shared upload budget and completion point for both kinds of storage. */
final class TerrainArena implements AutoCloseable {
    private static final UploadBudget BUDGET = new UploadBudget(128, 8L << 20);
    private static final int SORTED_INDEX_BYTES = 16 << 20;
    private final TerrainRanges ranges, indexRanges;
    private final GlBuffer vertices, indices;
    private final ResourceRetirementQueue<AutoCloseable> retirement = new ResourceRetirementQueue<>(
            TerrainArena::completion, () -> {}, () -> {});
    private int copiedRequests;
    private long copiedBytes, indexBytes, budgetMisses, capacityMisses;
    private boolean closed;

    TerrainArena(int capacityBytes, boolean ordered) {
        ranges = new TerrainRanges(capacityBytes / TerrainGeometry.STRIDE);
        indexRanges = ordered ? new TerrainRanges(SORTED_INDEX_BYTES / Short.BYTES) : null;
        vertices = allocate(GlBuffer.staticVertexBuffer(), capacityBytes);
        boolean ready = false;
        try {
            indices = ordered ? allocate(GlBuffer.staticIndexBuffer(), SORTED_INDEX_BYTES) : null;
            ready = true;
        } finally {
            if (!ready) vertices.close();
        }
    }

    private static GlBuffer allocate(GlBuffer buffer, int bytes) {
        try {
            buffer.allocateGpuOnlyStorage(bytes);
            if (buffer.reportedStorageBytes() != bytes) throw new IllegalStateException("Cannot allocate terrain buffer");
            return buffer;
        } catch (RuntimeException | Error failure) {
            buffer.close();
            throw failure;
        }
    }

    int bufferId() { return vertices.id(); }
    int indexBufferId() { return indices.id(); }
    long copiedBytes() { return copiedBytes; }
    long evictions() { return ranges.evictions() + (indexRanges == null ? 0 : indexRanges.evictions()); }
    long failedSearches() { return ranges.failedSearches() + (indexRanges == null ? 0 : indexRanges.failedSearches()); }
    long indexBytes() { return indexBytes; }
    long budgetMisses() { return budgetMisses; }
    long capacityMisses() { return capacityMisses; }
    long submittedThrough() { return retirement.submittedThrough(); }
    long completedThrough() { return retirement.completedThrough(); }
    int pendingBatches() {
        return retirement.size() + (ranges.hasPending() || indexRanges != null && indexRanges.hasPending() ? 1 : 0);
    }
    BufferArena.Snapshot snapshot() { return ranges.snapshot(); }
    BufferArena.Snapshot indexSnapshot() { return indexRanges == null ? null : indexRanges.snapshot(); }

    void beginFrame(long previousFrame) {
        var vertexBatch = ranges.drain(previousFrame);
        var indexBatch = indexRanges == null ? null : indexRanges.drain(previousFrame);
        if (vertexBatch != null || indexBatch != null) {
            // Both lists share one completion point, including the last external callback.
            retirement.retire(join(vertexBatch, indexBatch), true);
        }
        retirement.collect(false);
        copiedRequests = 0;
        copiedBytes = 0;
    }

    private static AutoCloseable join(AutoCloseable first, AutoCloseable second) {
        if (first == null) return second;
        if (second == null) return first;
        return () -> {
            try (second) {
                first.close();
            }
        };
    }

    TerrainRanges.Slot resolve(TerrainGeometry geometry, TerrainRanges.Visibility layer) {
        var current = geometry.slot;
        if (current != null && current.use(ranges, geometry.revision(), layer)) return current;
        return geometry.slot = copy(geometry, layer, geometry.source(), geometry.vertices(), TerrainGeometry.STRIDE,
                ranges, vertices, geometry.revision());
    }

    TerrainRanges.Slot resolveIndices(TerrainGeometry geometry, TerrainRanges.Visibility layer) {
        var current = geometry.indexSlot;
        if (current != null && current.use(indexRanges, geometry.indexRevision(), layer)) return current;
        return geometry.indexSlot = copy(geometry, layer, geometry.indexSource(), geometry.indexCount(), Short.BYTES,
                indexRanges, indices, geometry.indexRevision());
    }

    private TerrainRanges.Slot copy(TerrainGeometry geometry, TerrainRanges.Visibility layer, int source,
                                    int units, int stride, TerrainRanges pool, GlBuffer destination, long revision) {
        if (source <= 0 || units <= 0) return null;
        long length = (long) units * stride;
        if (copiedRequests >= BUDGET.maxRequests() || length > BUDGET.maxBytes() - copiedBytes) {
            budgetMisses++;
            return null;
        }
        var slot = pool.allocate(geometry, units, revision, layer);
        if (slot == null) {
            capacityMisses++;
            return null;
        }
        try {
            glCopyNamedBufferSubData(source, destination.id(), 0, (long) slot.offset() * stride, length);
        } catch (RuntimeException | Error problem) {
            slot.retire();
            throw problem;
        }
        copiedRequests++;
        copiedBytes += length;
        if (destination == indices) indexBytes += length;
        return slot;
    }

    private static ResourceRetirementQueue.Completion completion() {
        GpuFence fence = GpuFence.insert();
        return new ResourceRetirementQueue.Completion() {
            @Override
            public boolean isComplete() { return fence.isSignaled(); }
            @Override
            public void await() {
                if (!fence.waitFor(1_000_000_000L)) throw new IllegalStateException("Timed out waiting for terrain retirement");
            }
            @Override public void close() { fence.close(); }
        };
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        // A live slot may have drawn since the last retired batch. Prove this final
        // prefix too, not just the batches already queued. Only world teardown waits.
        retirement.retire(() -> {
            ranges.detachAll();
            if (indexRanges != null) indexRanges.detachAll();
            try {
                if (indices != null) indices.close();
            } finally {
                vertices.close();
            }
        }, true);
        retirement.collect(true);
    }

}
