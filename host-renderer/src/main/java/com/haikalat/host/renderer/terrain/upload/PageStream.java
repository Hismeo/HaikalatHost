package com.haikalat.host.renderer.terrain.upload;

import com.haikalat.host.renderer.diagnostics.Counters;
import com.haikalat.host.renderer.resource.mesh.QuadIndices;
import com.haikalat.host.renderer.terrain.mesh.CompactVertices;
import com.haikalat.host.renderer.terrain.mesh.SectionMesh;
import com.haikalat.host.renderer.terrain.sort.TranslucentOrder;
import com.kaleblangley.haikalat.gpu.memory.BufferArena;
import org.lwjgl.system.MemoryUtil;
import java.nio.IntBuffer;
import java.util.ArrayList;

/** Adjacent, same-page reservations share a single transfer. Sorted and fixed streams never flush one another. */
final class PageStream implements AutoCloseable {
    record Allocation(TerrainPage page, BufferArena.Allocation range, int quads) {
        int firstVertex() { return range.offset() * 4; }
        int firstIndex() { return range.offset() * 6; }
        void release() {
            range.close();
            page.liveQuads -= quads;
        }
    }

    private static final int PAGE_QUADS = 1 << 18;
    private final int wordsPerQuad;
    private final boolean compact;
    private final ArrayList<TerrainPage> pages = new ArrayList<>();
    private final Counters counters;
    private final QuadIndices shared;
    private final TerrainTransfer transfer;
    private IntBuffer scratch=MemoryUtil.memAllocInt(131072);
    private IntBuffer vertices=scratch;
    private int start;
    private IntBuffer indices;
    private TerrainPage current;
    private int first;

    PageStream(Counters counters,QuadIndices shared,boolean compact) { this(counters,shared,compact,null); }

    PageStream(Counters counters,QuadIndices shared,boolean compact,TerrainTransfer transfer) {
        this.transfer=transfer;
        this.compact = compact;
        this.wordsPerQuad = (compact ? CompactVertices.WORDS : SectionMesh.WORDS) * 4;
        this.counters = counters;
        this.shared = shared;
        if (shared == null) indices = MemoryUtil.memAllocInt(16384);
    }

    /** Keep a replacement in the same draw group whenever the page has a second free range.
     * Its previous range is still in use by the GPU until the retirement fence completes. */
    Allocation reserve(int quads, Allocation previous) {
        if (quads == 0) return null;
        TerrainPage preferred = previous == null ? null : previous.page();
        for (int i = preferred == null ? 0 : -1; ; i++) {
            if (i == pages.size()) {
                int capacity = shared == null && i == 0 ? PAGE_QUADS / 2 : PAGE_QUADS;
                pages.add(new TerrainPage(Math.max(capacity, quads), shared, compact));
            }
            TerrainPage page = i < 0 ? preferred : pages.get(i);
            if (i >= 0 && page == preferred) continue;
            // A replacement needs a second live allocation until its predecessor's fence.
            // Leave <1% on fixed pages for these edits. Skip full pages without walking their holes.
            if (page.liveQuads != 0) {
                int capacity = page.space.capacity();
                int reserve = page == preferred || shared == null ? 0 : capacity >>> 7;
                if (quads > capacity - page.liveQuads - reserve) continue;
            }
            var range = page.space.tryAllocate(quads);
            if (range == null) continue;
            try {
                int words = quads * wordsPerQuad;
                if (current != page || first + (vertices.position()-start) / wordsPerQuad != range.offset()
                        || vertices.remaining() < words || indices != null && indices.remaining() < quads * 6) {
                    flush();
                    var destination=transfer==null ? null : transfer.acquire(words);
                    if (destination==null) {
                        scratch=ensure(scratch,words);
                        destination=scratch;
                    }
                    vertices=destination;
                    start=vertices.position();
                    if (indices != null) indices = ensure(indices, quads * 6);
                    current = page;
                    first = range.offset();
                }
                if (preferred != null && preferred != page) counters.pageMigrations++;
                var allocation = new Allocation(page, range, quads);
                page.liveQuads += quads;
                return allocation;
            } catch (RuntimeException | Error error) {
                range.close();
                throw error;
            }
        }
    }

    private static IntBuffer ensure(IntBuffer buffer, int size) {
        return buffer.capacity() >= size ? buffer : MemoryUtil.memRealloc(buffer, Integer.highestOneBit(size - 1) * 2);
    }

    void append(int[] data) { vertices.put(data); }
    void append(int[] data, int words) { vertices.put(data,0,words); }
    void order(TranslucentOrder order) { order.write(indices); }

    void flush() {
        if (current == null) return;
        try {
            long bytes=(long)(vertices.position()-start)*Integer.BYTES;
            long offset=(long)first*wordsPerQuad*Integer.BYTES;
            if (vertices==scratch) {
                if (transfer!=null) transfer.spill(vertices.flip(),current.vertices,offset);
                else current.vertices.update(offset,vertices.flip());
            } else transfer.submit(current.vertices,offset);
            counters.vertexUploads+=bytes;
            counters.vertexWrites++;
            if (indices != null) updateOrder(current, first * 6);
        } finally {
            discardPending();
        }
    }

    void discardPending() {
        current=null;
        start=0;
        vertices=scratch.clear();
        if (indices != null) indices.clear();
    }

    void resort(Allocation allocation, TranslucentOrder order, int count) {
        flush();
        indices = ensure(indices, count);
        try {
            order.write(indices);
            updateOrder(allocation.page, allocation.firstIndex());
        } finally {
            indices.clear();
        }
    }

    private void updateOrder(TerrainPage page, int firstIndex) {
        page.indices.update((long)firstIndex * Integer.BYTES, indices.flip());
        counters.indexUploads += (long)indices.limit() * Integer.BYTES;
        counters.indexWrites++;
    }

    void collect() {
        for (int i = pages.size() - 1; i > 0; i--) {
            if (pages.get(i).liveQuads == 0) pages.remove(i).close();
        }
    }

    record Occupancy(long reserved, long live, long faceStorage, long faceLive) {
        static final Occupancy NONE = new Occupancy(0,0,0,0);
    }

    Occupancy occupancy() {
        long reserved = 0, live = 0, faceStorage = 0, faceLive = 0;
        for (var page : pages) {
            reserved += page.space.capacity();
            live += page.liveQuads;
            if (page.faceBytes() != 0) {
                faceStorage += page.faceBytes();
                faceLive += page.liveQuads * 12L;
            }
        }
        return new Occupancy(reserved, live, faceStorage, faceLive);
    }

    @Override public void close() {
        for (var page : pages) page.close();
        pages.clear();
        MemoryUtil.memFree(scratch);
        if (indices != null) MemoryUtil.memFree(indices);
    }
}
