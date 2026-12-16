package com.haikalat.host.renderer.terrain;

import com.kaleblangley.haikalat.backend.buffer.GlBuffer;
import com.kaleblangley.haikalat.backend.sync.GpuFence;
import com.kaleblangley.haikalat.gpu.memory.BufferArena;
import com.kaleblangley.haikalat.gpu.resource.ResourceRetirementQueue;
import com.kaleblangley.haikalat.gpu.transfer.UploadBudget;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;

import static org.lwjgl.opengl.GL45C.*;

/** Bounded geometry storage with one completion point for virtual, mirrored and index ranges. */
final class TerrainArena implements AutoCloseable {
    private static final UploadBudget BUDGET = new UploadBudget(128, 8L << 20);
    private static final int SORTED_INDEX_BYTES = 16 << 20;
    private final TerrainRanges ranges, indexRanges;
    private final GlBuffer[] vertices;
    private final GlBuffer indices;
    private final long[] directByLayer = new long[4], mirrorByLayer = new long[4], refusalsByLayer = new long[4];
    private long growthNs, retirementNs;
    private final TerrainRanges.Relocation relocation = this::copyRange;
    private final int indexBase;
    private final boolean timed, virtualBuffers;
    private long allocationNs, mirrorNs, compactNs, faceUploadNs, mirrorRequests, faceRequests;
    private long directRequests, directBytes, directNs, directFallbacks, vertexMirrorBytes, solidMirrorBytes;
    private ByteBuffer scratch;
    private final ResourceRetirementQueue<AutoCloseable> retirement = new ResourceRetirementQueue<>(
            TerrainArena::completion, () -> {}, () -> {});
    private int copiedRequests;
    private long copiedBytes, indexBytes, budgetMisses, capacityMisses;
    private boolean closed;

    TerrainArena(int capacityBytes, boolean ordered, boolean faces, boolean timed) {
        this(capacityBytes, ordered, faces, timed, false);
    }

    TerrainArena(int capacityBytes, boolean ordered, boolean faces, boolean timed, boolean virtualBuffers) {
        this(ArenaLayout.fixed(capacityBytes), ordered, faces, timed, virtualBuffers);
    }

    TerrainArena(ArenaLayout layout, boolean ordered, boolean faces, boolean timed, boolean virtualBuffers) {
        this.timed = timed;
        this.virtualBuffers = virtualBuffers;
        int indexCapacity = faces ? SORTED_INDEX_BYTES * 2 : SORTED_INDEX_BYTES;
        indexBase = faces ? QuadFaces.SEQUENTIAL_INDICES : 0;
        ranges = new TerrainRanges(layout.initialBytes() / TerrainGeometry.STRIDE,
                layout.maximumBytes() / TerrainGeometry.STRIDE, layout.growthBytes() / TerrainGeometry.STRIDE,
                layout.budgetLayers(), this::grow, layout.preferredLayer());
        indexRanges = ordered ? new TerrainRanges(indexCapacity / Short.BYTES) : null;
        vertices = new GlBuffer[layout.maxBlocks()];
        vertices[0] = allocate(GlBuffer.staticVertexBuffer(), layout.initialBytes(), virtualBuffers);
        boolean ready = false;
        GlBuffer elements = null;
        try {
            if (ordered) elements = allocate(GlBuffer.staticIndexBuffer(), indexCapacity + indexBase * Short.BYTES, faces);
            indices = elements;
            if (faces) {
                // Shared sequential prefix for small, unclassified, or upload-budget-limited draws.
                scratch = MemoryUtil.memAlloc(indexBase * Short.BYTES);
                for (int i = 0; i < QuadFaces.MAX_VERTICES; i += 4)
                    scratch.putShort((short) i).putShort((short) (i + 1)).putShort((short) (i + 2))
                            .putShort((short) (i + 2)).putShort((short) (i + 3)).putShort((short) i);
                indices.update(0L, scratch.flip());
            }
            ready = true;
        } finally {
            if (!ready) {
                if (scratch != null) MemoryUtil.memFree(scratch);
                if (elements != null) elements.close();
                vertices[0].close();
            }
        }
    }

    private static GlBuffer allocate(GlBuffer buffer, int bytes, boolean updates) {
        try {
            if (updates) buffer.allocateDynamicStorage(bytes);
            else buffer.allocateGpuOnlyStorage(bytes);
            if (buffer.reportedStorageBytes() != bytes) throw new IllegalStateException("Cannot allocate terrain buffer");
            return buffer;
        } catch (RuntimeException | Error failure) {
            buffer.close();
            throw failure;
        }
    }

    private boolean grow(int block, int units) {
        long start = timed ? System.nanoTime() : 0;
        try {
            vertices[block] = allocate(GlBuffer.staticVertexBuffer(), units * TerrainGeometry.STRIDE, virtualBuffers);
            return true;
        } catch (RuntimeException unavailable) {
            com.mojang.logging.LogUtils.getLogger().warn("Cannot extend terrain vertex storage. Keeping existing blocks.", unavailable);
            return false;
        } finally {
            if (timed) growthNs += System.nanoTime() - start;
        }
    }

    private int copyRange(int source, int offset, int target, int start, int units) {
        int buffer = vertices[target].id();
        glCopyNamedBufferSubData(vertices[source].id(), buffer,
                (long) offset * TerrainGeometry.STRIDE, (long) start * TerrainGeometry.STRIDE,
                (long) units * TerrainGeometry.STRIDE);
        return buffer;
    }

    int bufferId() { return bufferId(0); }
    int bufferId(int block) { return vertices[block].id(); }
    int blockCount() { return ranges.blockCount(); }
    void replay(TerrainLayer layer) {
        if (ranges.budget() != null) ranges.budget().replay(layer.ordinal());
    }
    int indexBufferId() { return indices.id(); }
    int firstIndex(TerrainRanges.Slot slot) { return indexBase + slot.offset(); }
    long copiedBytes() { return copiedBytes; }
    String transferCounters() {
        return " allocationNs=" + allocationNs + " mirrorNs=" + mirrorNs + " compactNs=" + compactNs
                + " faceUploadNs=" + faceUploadNs + " mirrorRequests=" + mirrorRequests + " faceRequests=" + faceRequests
                + " vertexMirrorBytes=" + vertexMirrorBytes + " solidMirrorBytes=" + solidMirrorBytes
                + " directRequests=" + directRequests + " directBytes=" + directBytes
                + " directFallbacks=" + directFallbacks + " directNs=" + directNs + " growthNs=" + growthNs
                + " retirementNs=" + retirementNs + ranges.directCounters() + layerCounters();
    }

    private String layerCounters() {
        String[] names = {"Solid", "Mipped", "Cutout", "Translucent"};
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < names.length; i++) {
            text.append(" direct").append(names[i]).append("Bytes=").append(directByLayer[i])
                    .append(" mirrored").append(names[i]).append("Bytes=").append(mirrorByLayer[i])
                    .append(" rejected").append(names[i]).append('=').append(refusalsByLayer[i]);
            var budget = ranges.budget();
            if (budget != null && i < budget.layers()) {
                text.append(" target").append(names[i]).append("Bytes=").append((long) budget.target(i) * TerrainGeometry.STRIDE)
                        .append(" live").append(names[i]).append("Bytes=").append((long) budget.live(i) * TerrainGeometry.STRIDE);
            }
        }
        return text.toString();
    }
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
        long start = timed ? System.nanoTime() : 0;
        ranges.rebalance(relocation);
        var vertexBatch = ranges.drain(previousFrame);
        var indexBatch = indexRanges == null ? null : indexRanges.drain(previousFrame);
        if (vertexBatch != null || indexBatch != null) {
            // Both lists share one completion point, including the last external callback.
            retirement.retire(join(vertexBatch, indexBatch), true);
        }
        retirement.collect(false);
        if (timed) retirementNs += System.nanoTime() - start;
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

    /**
     * Replaces a required vanilla upload. The optional mirror/face budget is independent.
     * False leaves the caller's bytes intact and the original upload still to be issued.
     */
    boolean upload(TerrainGeometry geometry, ByteBuffer bytes, TerrainGeometry.VertexBinding binding) {
        if (!virtualBuffers || closed || !geometry.acceptsDirect(bytes)) {
            refusalsByLayer[geometry.layer().ordinal()]++;
            directFallbacks++;
            return false;
        }
        long before = timed ? System.nanoTime() : 0;
        int length = bytes.remaining();
        var slot = ranges.allocate(geometry, length / TerrainGeometry.STRIDE, geometry.revision(), null);
        if (timed) allocationNs += System.nanoTime() - before;
        if (slot == null) {
            capacityMisses++;
            refusalsByLayer[geometry.layer().ordinal()]++;
            directFallbacks++;
            return false;
        }
        try {
            if (timed) before = System.nanoTime();
            var buffer = vertices[slot.block()];
            buffer.update((long) slot.offset() * TerrainGeometry.STRIDE, bytes);
            geometry.bind(slot, buffer.id(), binding);
            if (timed) directNs += System.nanoTime() - before;
        } catch (RuntimeException | Error failure) {
            slot.retire();
            throw failure;
        }
        directRequests++;
        directByLayer[geometry.layer().ordinal()] += length;
        directBytes += length;
        return true;
    }

    TerrainRanges.Slot resolve(TerrainGeometry geometry, TerrainRanges.Visibility layer) {
        if (geometry.vertices() == 0) return null;
        if (ranges.budget() != null) ranges.budget().observe(geometry.layer().ordinal(), geometry.vertices());
        var current = geometry.slot;
        if (current != null && current.use(ranges, geometry.revision(), layer)) return current;
        // A different arena cannot take over an existing VAO lease. Dedicated
        // fallback uploads remain eligible for the usual budgeted mirror.
        if (geometry.virtual()) return null;
        return geometry.slot = copy(geometry, layer, geometry.source(), geometry.vertices(), TerrainGeometry.STRIDE,
                ranges, geometry.revision());
    }

    TerrainRanges.Slot resolveIndices(TerrainGeometry geometry, TerrainRanges.Visibility layer) {
        var current = geometry.indexSlot;
        if (current != null && current.use(indexRanges, geometry.indexRevision(), layer)) return current;
        return geometry.indexSlot = copy(geometry, layer, geometry.indexSource(), geometry.indexCount(), Short.BYTES,
                indexRanges, geometry.indexRevision());
    }

    /** Rewrite only the surviving local indices. In-flight ranges still retire through the shared fence. */
    TerrainRanges.Slot resolveFaces(TerrainGeometry geometry, TerrainRanges.Visibility layer, int mask) {
        var existing = geometry.indexSlot;
        if (existing != null && geometry.indexMask == mask && existing.use(indexRanges, geometry.revision(), layer)) {
            return existing;
        }
        int count = geometry.faces.remaining(mask) * 6;
        if (count == 0 || count * 8 > geometry.indexCount() * 7) return null;
        int bytes = count * Short.BYTES;
        if (copiedRequests >= BUDGET.maxRequests() || bytes > BUDGET.maxBytes() - copiedBytes) {
            budgetMisses++;
            return null;
        }
        long before = timed ? System.nanoTime() : 0;
        var slot = indexRanges.allocate(geometry, count, geometry.revision(), layer);
        if (timed) allocationNs += System.nanoTime() - before;
        if (slot == null) {
            capacityMisses++;
            return null;
        }
        try {
            if (timed) before = System.nanoTime();
            geometry.faces.write(scratch.clear(), mask);
            if (scratch.position() != bytes) throw new IllegalStateException("Unexpected face index length");
            if (timed) {
                long now = System.nanoTime();
                compactNs += now - before;
                before = now;
            }
            indices.update((long) firstIndex(slot) * Short.BYTES, scratch.flip());
            if (timed) {
                faceUploadNs += System.nanoTime() - before;
                faceRequests++;
            }
        } catch (RuntimeException | Error failure) {
            slot.retire();
            throw failure;
        }
        if (existing != null) existing.retire();
        copiedRequests++;
        copiedBytes += bytes;
        indexBytes += bytes;
        geometry.indexMask = mask;
        return geometry.indexSlot = slot;
    }

    private TerrainRanges.Slot copy(TerrainGeometry geometry, TerrainRanges.Visibility layer, int source,
                                    int units, int stride, TerrainRanges pool, long revision) {
        if (source <= 0 || units <= 0) return null;
        long length = (long) units * stride;
        if (copiedRequests >= BUDGET.maxRequests() || length > BUDGET.maxBytes() - copiedBytes) {
            budgetMisses++;
            return null;
        }
        long before = timed ? System.nanoTime() : 0;
        var slot = pool.allocate(geometry, units, revision, layer);
        if (timed) allocationNs += System.nanoTime() - before;
        if (slot == null) {
            capacityMisses++;
            return null;
        }
        GlBuffer destination = pool == indexRanges ? indices : vertices[slot.block()];
        try {
            int first = pool == indexRanges ? firstIndex(slot) : slot.offset();
            if (timed) before = System.nanoTime();
            glCopyNamedBufferSubData(source, destination.id(), 0, (long) first * stride, length);
            if (timed) {
                mirrorNs += System.nanoTime() - before;
                mirrorRequests++;
            }
        } catch (RuntimeException | Error problem) {
            slot.retire();
            throw problem;
        }
        copiedRequests++;
        copiedBytes += length;
        if (destination == indices) indexBytes += length;
        else {
            vertexMirrorBytes += length;
            mirrorByLayer[geometry.layer().ordinal()] += length;
            if (geometry.solid()) solidMirrorBytes += length;
        }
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
        if (closed) {
            retirement.collect(true);
            return;
        }
        // World/reload boundaries may precede VertexBuffer.close(). Transfer any
        // still-live vertices back before the last fence, including the copy itself.
        if (virtualBuffers) ranges.materializeAll();
        closed = true;
        if (scratch != null) { MemoryUtil.memFree(scratch); scratch = null; }
        // A live slot may have drawn since the last retired batch. Prove this final
        // prefix too, not just the batches already queued. Only world teardown waits.
        retirement.retire(() -> {
            ranges.detachAll();
            if (indexRanges != null) indexRanges.detachAll();
            try {
                if (indices != null) indices.close();
            } finally {
                for (GlBuffer buffer : vertices) if (buffer != null) buffer.close();
            }
        }, true);
        retirement.collect(true);
    }

}
