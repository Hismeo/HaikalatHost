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
            this.bounds = mesh.bounds();
            if (bounds!=null && order!=null && interior!=null && interior.order!=null) {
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

        private void release() {
            if (--references>0) return;
            if (references<0) throw new IllegalStateException("Double retirement of terrain allocation");
            if (interior!=null) interior.release();
            if (packed != null) packed.release();
            if (fixed != null) fixed.release();
            if (sorted != null) sorted.release();
        }
    }

    private final QuadIndices shared = new QuadIndices();
    private final PageStream fixed, packed, sorted;
    private final TerrainTransfer transfer;
    private final Counters counters;
    private final ResourceRetirementQueue<AutoCloseable> retired = new ResourceRetirementQueue<>(
            this::fence, () -> {}, () -> {});
    private ArrayList<Slice> pendingFree = new ArrayList<>();
    private int largest;
    private long generation;

    public TerrainArena(Counters counters, boolean compact) { this(counters,compact,false); }

    public TerrainArena(Counters counters,boolean compact,boolean stageVertices) {
        this.counters=counters;
        // The prevalent fixed format gets the ring. The exceptional format and
        // translucent order updates remain independent and cannot split its runs.
        transfer=stageVertices ? new TerrainTransfer(counters) : null;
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
                b.live() * 24 + shared.bytes() + a.faceLive() + p.faceLive(), counters.vertexUploads, counters.indexUploads,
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
                    interior=allocate(split.interior(),null,null,dx,dy,dz);
            } else if (previous!=null && previous.interior!=null) {
                interior=previous.interior;
                interior.references++;
            }
        }
        if (mesh.bytes()==0 && interior==null) return null;
        try {
            return allocate(mesh,previous,interior,dx,dy,dz);
        } catch (RuntimeException | Error failure) {
            if (interior!=null) interior.release();
            throw failure;
        }
    }

    private Slice allocate(SectionMesh mesh, Slice previous, Slice interior, float dx, float dy, float dz) {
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
        Allocation stable = transparent==0 || interior==null ? null : interior.sorted;
        int sortedCount = transparent + (stable==null ? 0 : stable.quads());
        if (transparent==0 && interior!=null && interior.order!=null) sort(interior,dx,dy,dz);
        Allocation a = fixed.reserve(ordinary, previous == null ? null : previous.fixed);
        Allocation b = null, p = null;
        try {
            b = sorted.reserve(sortedCount, stable!=null ? stable : previous==null ? null : previous.sorted);
            if (compact != 0) p = packed.reserve(compact, previous == null ? null : previous.packed);
            TranslucentOrder order = null;
            if (stable!=null) {
                // Reserve all indices but normally write only the border vertices. If page
                // pressure separates them, keep the draw local with a GPU-side copy.
                int first = stable.firstVertex();
                if (stable.page()!=b.page()) {
                    int stride=VertexFormat.BYTES;
                    first=b.firstVertex()+transparent*4;
                    TerrainTransfer.copy(stable.page().vertices,(long)stable.firstVertex()*stride,
                            b.page().vertices,(long)first*stride,4L*stable.quads()*stride);
                }
                order=new TranslucentOrder(interior.order,first,water,b.firstVertex(),mesh.partition().waterBefore());
            } else if (transparent!=0) order=new TranslucentOrder(water);
            if (order != null) order.update(dx, dy, dz);
            var slice = new Slice(mesh, a, p, b, order, ++generation, interior);
            int shortVertex = p == null ? 0 : p.firstVertex();
            int vertex = a == null ? 0 : a.firstVertex();
            for (int i = 0; i < Layer.COUNT; i++) {
                int[] data = mesh.layers()[i];
                if (data.length == 0) continue;
                int quads = mesh.quads(i);
                slice.count[i] = quads * 6;
                if (i == SORTED) {
                    slice.count[i] = sortedCount*6;
                    slice.base[i] = stable==null ? b.firstVertex() : 0;
                    sorted.append(data);
                    sorted.order(order);
                } else {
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
            }
            counters.packedQuads += packedDraws;
            counters.packedExtraBytes += (long)(compact-packedDraws) * 4 * VertexFormat.COMPACT_BYTES;
            counters.terrainQuads += (long)ordinary + packedDraws + transparent;
            return slice;
        } catch (RuntimeException | Error error) {
            if (a != null) a.release();
            if (b != null) b.release();
            if (p != null) p.release();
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
        try {
            fixed.flush();
            if (packed!=null) packed.flush();
        } finally {
            if (transfer!=null) transfer.endBatch();
        }
        sorted.flush();
    }

    public boolean sort(Slice slice, float x, float y, float z) {
        slice=slice.primary(SORTED);
        if (slice == null || slice.order == null || !slice.order.moved(x,y,z) || !slice.order.update(x, y, z)) return false;
        sorted.resort(slice.sorted, slice.order, slice.count[SORTED]);
        return true;
    }

    @Override public void retire(Slice mesh) {
        if (mesh == null || mesh.retired) return;
        mesh.retired = true;
        pendingFree.add(mesh);
    }

    public void collect() {
        if (!pendingFree.isEmpty()) {
            var batch = pendingFree;
            pendingFree = new ArrayList<>();
            retired.retire(() -> batch.forEach(Slice::release), true);
        }
        retired.collect(false);
        fixed.collect();
        if (packed != null) packed.collect();
        sorted.collect();
    }

    public int pending() { return retired.size() + pendingFree.size(); }

    private ResourceRetirementQueue.Completion fence() {
        GpuFence f = GpuFence.insert();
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
        collect();
        retired.collect(true);
        if (retired.size() != 0 || retired.unknownSize() != 0 || counters.fenceIssued != counters.fenceComplete) {
            throw new IllegalStateException("Incomplete GPU retirement");
        }
        if (transfer!=null) transfer.close();
        fixed.close();
        if (packed != null) packed.close();
        sorted.close();
        shared.close();
    }
}
