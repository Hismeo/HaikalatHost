package com.haikalat.host.renderer.terrain.upload;

import com.haikalat.host.renderer.api.asset.Layer;
import com.haikalat.host.renderer.api.output.TerrainStorage;
import com.haikalat.host.renderer.diagnostics.Counters;
import com.haikalat.host.renderer.resource.mesh.VertexFormat;
import com.haikalat.host.renderer.terrain.mesh.SectionMesh;
import com.haikalat.host.renderer.terrain.sort.TranslucentOrder;
import com.haikalat.host.renderer.resource.mesh.QuadIndices;
import com.haikalat.host.renderer.terrain.upload.PageStream.Allocation;
import com.kaleblangley.haikalat.backend.sync.GpuFence;
import com.kaleblangley.haikalat.gpu.resource.ResourceRetirementQueue;
import java.util.ArrayList;
import java.util.function.Supplier;
import static com.haikalat.host.renderer.terrain.lifecycle.TerrainFailures.*;

/** Terrain vertex ranges are local to a page. Only transparent surfaces require CPU index updates. */
public final class TerrainArena implements SectionUploader, AutoCloseable {
    private static final int SORTED = Layer.TRANSLUCENT.ordinal();

    public static final class Slice {
        private final Allocation fixed, packed, sorted;
        private final int packedLayers;
        public final int positionTails;
        public final SectionMesh.Bounds bounds;
        public final int[] base = new int[Layer.COUNT], count = new int[Layer.COUNT];
        public final int firstIndex;
        public final long generation;
        private final TranslucentOrder order;
        private boolean retired;
        // One interior can outlive several replacement borders, including failed publications.
        private final Slice interior;
        private int references=1;

        private Slice(SectionMesh mesh, Allocation fixed, Allocation packed, Allocation sorted,
                      TranslucentOrder order, long generation, Slice interior) {
            this.interior=interior;
            this.generation = generation;
            this.packed = packed;
            this.packedLayers = mesh.compactMask();
            int tails = 0;
            if (mesh.drawCounts() != null) {
                for (int i = 0; i < Layer.COUNT; i++) if (mesh.compact(i) && mesh.drawCounts()[i] != 0) tails |= 1<<i;
            }
            this.positionTails = tails;
            this.bounds = mesh.bounds()==null && interior!=null ? interior.bounds : mesh.bounds();
            if (mesh.bounds()!=null && order!=null && interior!=null && interior.order!=null && interior.bounds!=null) {
                var other=interior.bounds;
                bounds.minX=Math.min(bounds.minX,other.minX);
                bounds.minY=Math.min(bounds.minY,other.minY);
                bounds.minZ=Math.min(bounds.minZ,other.minZ);
                bounds.maxX=Math.max(bounds.maxX,other.maxX);
                bounds.maxY=Math.max(bounds.maxY,other.maxY);
                bounds.maxZ=Math.max(bounds.maxZ,other.maxZ);
            }
            this.fixed = fixed;
            this.sorted = sorted;
            this.order = order;
            firstIndex = sorted == null ? 0 : sorted.firstIndex();
        }

        public boolean present(int layer) {
            return count[layer]!=0 || interior!=null && interior.count[layer]!=0;
        }

        public int totalIndices(int layer) {
            if (interior==null || layer==SORTED && count[layer]!=0) return count[layer];
            return count[layer]+interior.count[layer];
        }

        public Slice primary(int layer) {
            return count[layer]!=0 ? this : interior;
        }

        /** Transparent indices already address both allocations in one ordered draw. */
        public Slice secondary(int layer) {
            return layer!=SORTED && count[layer]!=0 && interior!=null && interior.count[layer]!=0 ? interior : null;
        }

        public TerrainPage page(int layer) {
            if (layer == SORTED) return sorted.page();
            return ((packedLayers & 1<<layer) != 0 ? packed : fixed).page();
        }

        public int first(int layer) { return layer == SORTED ? firstIndex : 0; }

        public boolean needsSort(float x,float y,float z) {
            return order!=null && order.moved(x,y,z);
        }

        private Throwable release(Throwable failure) {
            if (--references>0) return failure;
            if (references<0) return append(failure,new IllegalStateException("Double retirement of terrain allocation"));
            if (interior!=null) failure=interior.release(failure);
            failure=releaseRange(failure,packed);
            failure=releaseRange(failure,fixed);
            return releaseRange(failure,sorted);
        }
    }

    private static Throwable releaseRange(Throwable failure,Allocation range) {
        if (range!=null) {
            try {
                range.release();
            } catch (RuntimeException | Error error) {
                return append(failure,error);
            }
        }
        return failure;
    }

    /** An upload can fail after switching pages or issuing a GPU copy, before
     * a Slice exists. Its disjoint reservations need the very same fence. */
    private static final class Retirements implements AutoCloseable {
        final ArrayList<Slice> slices = new ArrayList<>();
        ArrayList<Allocation> partial;

        void abandon(Allocation range) {
            if (range==null) return;
            if (partial==null) partial=new ArrayList<>(3);
            partial.add(range);
        }

        int size() { return slices.size()+(partial==null ? 0 : partial.size()); }

        @Override public void close() {
            Throwable failure=null;
            for (Slice s : slices) failure=s.release(failure);
            if (partial!=null) for (Allocation a : partial) failure=releaseRange(failure,a);
            rethrow(failure);
        }
    }

    private final QuadIndices shared = new QuadIndices();
    private final PageStream fixed, packed, sorted;
    private final TerrainTransfer transfer;
    private final Counters counters;
    private final Supplier<GpuFence> insert;
    private final ResourceRetirementQueue<AutoCloseable> retired = new ResourceRetirementQueue<>(
            this::fence, () -> {}, () -> {});
    private Retirements pendingFree = new Retirements();
    private boolean closed;
    private int largest;
    private long generation;

    public TerrainArena(Counters counters, boolean compact) { this(counters,compact,false); }

    public TerrainArena(Counters counters,boolean compact,boolean stageVertices) {
        this(counters,compact,stageVertices,GpuFence::insert);
    }

    TerrainArena(Counters counters,boolean compact,boolean stageVertices,Supplier<GpuFence> insert) {
        this.counters=counters;
        this.insert=insert;
        // The prevalent fixed format gets the ring. The exceptional format and
        // translucent order updates remain independent and cannot split its runs.
        transfer=stageVertices ? new TerrainTransfer(counters,insert) : null;
        fixed=new PageStream(counters,shared,false,compact ? null : transfer);
        packed=compact ? new PageStream(counters,shared,true,transfer) : null;
        sorted=new PageStream(counters,null,false,null);
    }

    public TerrainStorage storage() {
        var a = fixed.occupancy();
        var b = sorted.occupancy();
        var p = packed == null ? PageStream.Occupancy.NONE : packed.occupancy();
        long reserved = (a.reserved()+b.reserved()) * 4 * VertexFormat.BYTES + p.reserved() * 4 * VertexFormat.COMPACT_BYTES;
        long live = (a.live()+b.live()) * 4 * VertexFormat.BYTES + p.live() * 4 * VertexFormat.COMPACT_BYTES;
        return new TerrainStorage(reserved, live, b.reserved() * 24 + shared.bytes() + a.faceStorage() + p.faceStorage(),
                b.indexLive() * 24 + shared.bytes() + a.faceLive() + p.faceLive(), counters.vertexUploads, counters.indexUploads,
                counters.vertexWrites, counters.indexWrites, counters.fenceIssued, counters.fenceComplete,
                retired.size(), counters.indexedDraws, counters.drawGroups, counters.submitted,
                counters.callbacks, counters.handoffs);
    }

    @Override public Slice upload(SectionMesh mesh, Slice previous, float dx, float dy, float dz) {
        if (previous!=null && previous.retired) throw new IllegalStateException("Cannot replace a retired mesh");
        var split=mesh.partition();
        Slice interior=null;
        if (split!=null) {
            if (split.interior()!=null) {
                if (split.interior().bytes()!=0)
                    interior=allocate(split.interior(),null,null,true,dx,dy,dz);
            } else if (previous!=null && previous.interior!=null) {
                interior=previous.interior;
                interior.references++;
            }
        }
        if (mesh.bytes()==0 && interior==null) return null;
        try {
            return allocate(mesh,previous,interior,false,dx,dy,dz);
        } catch (RuntimeException | Error failure) {
            if (interior!=null) pendingFree.slices.add(interior);
            throw failure;
        }
    }

    private Slice allocate(SectionMesh mesh, Slice previous, Slice interior, boolean positionsOnly,
                           float dx, float dy, float dz) {
        int[] water = mesh.layers()[SORTED];
        int transparent = mesh.quads(SORTED);
        int ordinary = 0, compact = 0, packedDraws = 0;
        for (int i=0; i<Layer.COUNT; i++) {
            if (i == SORTED) continue;
            if (mesh.compact(i)) {
                compact += mesh.reservedQuads(i);
                packedDraws += mesh.quads(i);
            } else ordinary += mesh.quads(i);
        }
        if (compact != 0 && packed == null) throw new IllegalStateException("Packed terrain stream is disabled");
        Allocation stable = interior==null ? null : interior.sorted;
        Allocation a = fixed.reserve(ordinary, previous == null ? null : previous.fixed);
        Allocation b = null, p = null;
        try {
            b = sorted.reserve(transparent,previous==null ? null : previous.sorted,stable,positionsOnly);
            if (compact != 0) p = packed.reserve(compact, previous == null ? null : previous.packed);
            TranslucentOrder order = null;
            int base = b == null ? 0 : b.firstVertex();
            if (stable!=null) {
                // Both ranges must be addressable from one VAO, including an empty border.
                int first = stable.firstVertex();
                if (stable.page()!=b.page()) {
                    int stride=VertexFormat.BYTES;
                    first=b.firstVertex()+transparent*4;
                    TerrainTransfer.copy(stable.page().vertices,(long)stable.firstVertex()*stride,
                            b.page().vertices,(long)first*stride,4L*stable.quads()*stride);
                }
                if (transparent==0) {
                    base=first;
                    order=new TranslucentOrder(interior.order);
                } else {
                    base=0;
                    order=new TranslucentOrder(interior.order,first,water,b.firstVertex(),mesh.partition().waterBefore());
                }
            } else if (transparent!=0) order=new TranslucentOrder(water);
            var slice = new Slice(mesh, a, p, b, order, ++generation, interior);
            if (b != null) {
                if (transparent != 0) sorted.append(water);
                if (!positionsOnly) {
                    slice.count[SORTED] = b.indexQuads()*6;
                    slice.base[SORTED] = base;
                    order.update(dx,dy,dz);
                    sorted.order(order);
                }
            }
            int shortVertex = p == null ? 0 : p.firstVertex();
            int vertex = a == null ? 0 : a.firstVertex();
            for (int i = 0; i < Layer.COUNT; i++) {
                int[] data = mesh.layers()[i];
                if (i == SORTED || data.length == 0) continue;
                int quads = mesh.quads(i);
                slice.count[i] = quads * 6;
                largest = Math.max(largest, quads);
                if (mesh.compact(i)) {
                    slice.base[i] = shortVertex;
                    packed.append(data);
                    shortVertex += mesh.reservedQuads(i) * 4;
                } else {
                    slice.base[i] = vertex;
                    fixed.append(data, quads * 4 * SectionMesh.WORDS);
                    vertex += quads * 4;
                }
            }
            counters.packedQuads += packedDraws;
            counters.packedExtraBytes += (long)(compact-packedDraws) * 4 * VertexFormat.COMPACT_BYTES;
            counters.terrainQuads += (long)ordinary + packedDraws + transparent;
            return slice;
        } catch (RuntimeException | Error error) {
            pendingFree.abandon(a);
            pendingFree.abandon(b);
            pendingFree.abandon(p);
            throw error;
        }
    }

    @Override public void discardPending() {
        fixed.discardPending();
        if (packed != null) packed.discardPending();
        sorted.discardPending();
        // A page switch can have issued a copy even if a later mesh failed.
        if (transfer!=null) transfer.finish();
    }

    @Override public void flush() {
        int previous = shared.bytes();
        shared.ensure(largest);
        if (previous != shared.bytes()) {
            counters.indexUploads += shared.bytes();
            counters.indexWrites++;
        }
        fixed.flush();
        if (packed!=null) packed.flush();
        // The failure path calls discardPending(), which fences any earlier copies.
        if (transfer!=null) transfer.endBatch();
        sorted.flush();
    }

    public boolean sort(Slice slice, float x, float y, float z) {
        slice=slice.primary(SORTED);
        if (slice == null || slice.order == null || !slice.order.moved(x,y,z) || !slice.order.update(x, y, z)) return false;
        try {
            sorted.resort(slice.sorted, slice.order, slice.count[SORTED]);
        } catch (RuntimeException | Error failure) {
            slice.order.invalidate();
            throw failure;
        }
        return true;
    }

    @Override public void retire(Slice mesh) {
        if (mesh == null || mesh.retired) return;
        pendingFree.slices.add(mesh);
        mesh.retired = true;
    }

    public void collect() {
        if (pendingFree.size()!=0) {
            var batch = pendingFree;
            pendingFree = new Retirements();
            // The queue already owns the batch if completion capture throws.
            retired.retire(batch,true);
        }
        retired.collect(false);
        fixed.collect();
        if (packed != null) packed.collect();
        sorted.collect();
    }

    public int pending() { return retired.size() + pendingFree.size(); }

    private ResourceRetirementQueue.Completion fence() {
        GpuFence f = insert.get();
        counters.fenceIssued++;
        return new ResourceRetirementQueue.Completion() {
            public boolean isComplete() { return f.isSignaled(); }
            public void await() {
                if (!f.waitFor(5_000_000_000L)) throw new IllegalStateException("Timeout retiring terrain");
            }
            public void close() {
                f.close();
                counters.fenceComplete++;
            }
        };
    }

    @Override public void close() {
        if (closed) return;
        Throwable failure=attempt(null,this::collect);
        failure=attempt(failure,()->retired.collect(true));
        if (pending()!=0 || counters.fenceIssued!=counters.fenceComplete)
            failure=append(failure,new IllegalStateException("Incomplete GPU retirement"));
        // Keep outstanding completion handles alive for a retry in this context.
        if (pending()>retired.unknownSize()) rethrow(failure);
        closed=true;
        if (transfer!=null) failure=attempt(failure,transfer::close);
        failure=attempt(failure,fixed::close);
        if (packed!=null) failure=attempt(failure,packed::close);
        failure=attempt(failure,sorted::close);
        rethrow(attempt(failure,shared::close));
    }
}
