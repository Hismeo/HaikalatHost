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
    record Allocation(TerrainPage page, BufferArena.Allocation range, int quads,
                      BufferArena.Allocation order, int indexQuads) {
        int firstVertex() { return range == null ? 0 : range.offset() * 4; }
        int firstIndex() { return order == null ? 0 : order.offset() * 6; }
        void release() {
            if (range != null) {
                range.close();
                page.vertexMiss=Integer.MAX_VALUE;
                page.liveQuads -= quads;
            }
            if (order != null) {
                order.close();
                page.indexMiss=Integer.MAX_VALUE;
                page.liveIndexQuads -= indexQuads;
            }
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
    private int first, firstIndex;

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
        return reserve(quads,previous,null,false);
    }

    /** A split mesh keeps only its stable vertices. Each publication owns an independent
     * permutation over both parts. Copy the stable vertices only when changing pages. */
    Allocation reserve(int verticesToWrite, Allocation previous, Allocation stable, boolean interior) {
        int total = verticesToWrite + (stable == null ? 0 : stable.quads);
        if (total == 0) return null;
        int indexQuads = shared != null || interior ? 0 : total;
        TerrainPage preferred = previous == null ? null : previous.page();
        if (stable != null) preferred = stable.page;
        for (int i = preferred == null ? 0 : -1; ; i++) {
            if (i == pages.size()) {
                int capacity = shared == null && i == 0 ? PAGE_QUADS / 2 : PAGE_QUADS;
                pages.add(new TerrainPage(Math.max(capacity, total), shared, compact));
            }
            TerrainPage page = i < 0 ? preferred : pages.get(i);
            if (i >= 0 && page == preferred) continue;
            int quads = stable != null && stable.page == page ? verticesToWrite : total;
            if (quads>=page.vertexMiss || indexQuads>=page.indexMiss) continue;
            // A replacement needs a second live allocation until its predecessor's fence.
            // Leave <1% on fixed pages for these edits. Skip full pages without walking their holes.
            if (page.liveQuads != 0) {
                int capacity = page.space.capacity();
                int reserve = page == preferred || shared == null ? 0 : capacity >>> 7;
                if (quads > capacity - page.liveQuads - reserve) continue;
            }
            if (indexQuads > page.space.capacity() - page.liveIndexQuads) continue;
            var range = quads == 0 ? null : page.space.tryAllocate(quads);
            if (quads != 0 && range == null) {
                page.vertexMiss=quads;
                continue;
            }
            BufferArena.Allocation order = null;
            try {
                if (indexQuads != 0) {
                    order = page.indexSpace.tryAllocate(indexQuads);
                    if (order == null) {
                        page.indexMiss=indexQuads;
                        if (range != null) range.close();
                        continue;
                    }
                }
                int words = verticesToWrite * wordsPerQuad;
                if (current != page || vertices.remaining() < words
                        || words != 0 && vertices.position() != start
                            && first + (vertices.position()-start) / wordsPerQuad != range.offset()
                        || order != null && (indices.remaining() < indexQuads * 6
                            || indices.position() != 0 && firstIndex + indices.position() != order.offset() * 6)) {
                    flush();
                    var destination=transfer==null ? null : transfer.acquire(words);
                    if (destination==null) {
                        scratch=ensure(scratch,words);
                        destination=scratch;
                    }
                    vertices=destination;
                    start=vertices.position();
                    if (indices != null) indices = ensure(indices, indexQuads * 6);
                    current = page;
                }
                if (words != 0 && vertices.position() == start) first = range.offset();
                if (order != null && indices.position() == 0) firstIndex = order.offset() * 6;
                if (preferred != null && preferred != page) counters.pageMigrations++;
                var allocation = new Allocation(page, range, quads, order, indexQuads);
                page.liveQuads += quads;
                page.liveIndexQuads += indexQuads;
                return allocation;
            } catch (RuntimeException | Error error) {
                if (range != null) range.close();
                if (order != null) order.close();
                throw error;
            }
        }
    }

    private static IntBuffer ensure(IntBuffer buffer, int size) {
        return buffer.capacity() >= size ? buffer : MemoryUtil.memRealloc(buffer, Integer.highestOneBit(size - 1) * 2);
    }

    void append(int[] data) { vertices.put(data); }
    void append(int[] data, int words) { vertices.put(data,0,words); }

    /** One coalesced change to a range whose previous GPU reader has completed. */
    void patch(Allocation range, int[] data, int from, int end) {
        if (from==end) return;
        if (from<0 || from>end || end>range.quads*wordsPerQuad)
            throw new IllegalArgumentException("Patch outside allocation");
        flush();
        long offset=((long)range.range.offset()*wordsPerQuad+from)*Integer.BYTES;
        int length=end-from;
        var target=range.page.vertices;
        var mapped=transfer==null ? null : transfer.acquire(length);
        if (mapped!=null) {
            mapped.put(data,from,length);
            transfer.submit(target,offset);
        } else {
            scratch=ensure(scratch,length);
            try {
                scratch.clear().put(data,from,length).flip();
                if (transfer!=null) transfer.spill(scratch,target,offset);
                else target.update(offset,scratch);
            } finally {
                vertices=scratch.clear();
            }
        }
        counters.vertexUploads+=(long)length*Integer.BYTES;
        counters.vertexWrites++;
    }
    void order(TranslucentOrder order) { order.write(indices); }

    void flush() {
        if (current == null) return;
        try {
            long bytes=(long)(vertices.position()-start)*Integer.BYTES;
            long offset=(long)first*wordsPerQuad*Integer.BYTES;
            if (bytes != 0) {
                if (vertices==scratch) {
                    if (transfer!=null) transfer.spill(vertices.flip(),current.vertices,offset);
                    else current.vertices.update(offset,vertices.flip());
                } else transfer.submit(current.vertices,offset);
                counters.vertexUploads+=bytes;
                counters.vertexWrites++;
            }
            if (indices != null && indices.position() != 0) updateOrder(current, firstIndex);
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
            if (pages.get(i).liveQuads == 0 && pages.get(i).liveIndexQuads == 0) pages.remove(i).close();
        }
    }

    record Occupancy(long reserved, long live, long indexLive, long faceStorage, long faceLive) {
        static final Occupancy NONE = new Occupancy(0,0,0,0,0);
    }

    Occupancy occupancy() {
        long reserved = 0, live = 0, indexLive = 0, faceStorage = 0, faceLive = 0;
        for (var page : pages) {
            reserved += page.space.capacity();
            live += page.liveQuads;
            indexLive += page.liveIndexQuads;
            if (page.faceBytes() != 0) {
                faceStorage += page.faceBytes();
                faceLive += page.liveQuads * 12L;
            }
        }
        return new Occupancy(reserved, live, indexLive, faceStorage, faceLive);
    }

    @Override public void close() {
        for (var page : pages) page.close();
        pages.clear();
        MemoryUtil.memFree(scratch);
        if (indices != null) MemoryUtil.memFree(indices);
    }
}
