package com.haikalat.host.renderer.terrain.batch;

import com.haikalat.host.renderer.api.asset.Layer;
import com.haikalat.host.renderer.api.input.FrameInput;
import com.haikalat.host.renderer.diagnostics.Counters;
import com.haikalat.host.renderer.graph.WorldGraph;
import com.haikalat.host.renderer.graph.pipeline.CullState;
import com.haikalat.host.renderer.terrain.section.Section;
import com.haikalat.host.renderer.terrain.upload.TerrainArena.Slice;
import com.haikalat.host.renderer.terrain.upload.TerrainPage;
import com.haikalat.host.renderer.terrain.visibility.LayerChanges;
import com.haikalat.host.renderer.terrain.visibility.VisibleSections;
import com.kaleblangley.haikalat.backend.buffer.GlBuffer;
import com.kaleblangley.haikalat.core.command.CommandBuffer;
import com.kaleblangley.haikalat.render3d.geometry.GpuIndexedDrawCuller;
import com.kaleblangley.haikalat.rendering.geometry.IndexedDraw;
import org.joml.Vector3f;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.util.Arrays;
import static org.lwjgl.opengl.GL46C.*;

/** Resident draw table. Both instance offsets and optional bounds share a stable local origin. */
public final class TerrainBatch implements AutoCloseable {
    private final int stride;
    private final FaceCullState faces;
    private final Layer layer;
    private final GlBuffer commands = new GlBuffer(GL_DRAW_INDIRECT_BUFFER, GL_STREAM_DRAW);
    private final GlBuffer origins = new GlBuffer(GL_ARRAY_BUFFER, GL_STREAM_DRAW);
    private final GlBuffer bounds;
    private final CullState visibility = new CullState();
    private final Vector3f eye = new Vector3f(), originShift = new Vector3f();
    private Group[] groups = new Group[32];
    private int[] slots = new int[0];
    private long[] secondaryGeneration = new long[0];
    private Group[] groupOf = new Group[0];
    private final int[] edits = new int[LayerChanges.MAX_PATCHES];
    private final ResidentRows resident = new ResidentRows();
    private final TableRanges ranges=new TableRanges();
    private int used, size, span, x, y, z;
    private boolean positionTails;
    private ByteBuffer scratch = MemoryUtil.memAlloc(8192);
    private long version = -1;
    private GpuIndexedDrawCuller.Draws draws;

    private static final class Group {
        TerrainPage page;
        TerrainPage.FaceStorage output;
        boolean narrow, tails;
        int vao, first, count, previousCount;
        private int[] rows;

        // Opaque commands are stable within each page. No retired mesh or section
        // references escape the traversal. A complemented row is the second range.
        void append(int row) {
            if (rows == null) rows = new int[32];
            else if (count == rows.length) rows = Arrays.copyOf(rows,count*2);
            rows[count++] = row;
        }
    }

    public TerrainBatch(Layer layer, boolean compute, boolean gpuFaces) {
        this.layer = layer;
        faces = gpuFaces && layer != Layer.TRANSLUCENT && layer != Layer.TRIPWIRE ? new FaceCullState() : null;
        stride = faces == null ? GpuIndexedDrawCuller.COMMAND_BYTES : 32;
        bounds = compute ? new GlBuffer(GL_SHADER_STORAGE_BUFFER,GL_STREAM_DRAW) : null;
    }

    private Group group(TerrainPage page, int first) {
        if (used == groups.length) groups = Arrays.copyOf(groups,used*2);
        if (groups[used] == null) groups[used] = new Group();
        Group g = groups[used++];
        g.page = page;
        g.tails = false;
        g.narrow = faces != null;
        if (first >= 0) g.first = first; // Opaque groups keep the old offset as a placement hint.
        g.previousCount = g.count;
        g.count = 0;
        return g;
    }

    public boolean positionTails() { return positionTails; }
    public Vector3f originShift() { return originShift; }

    // All three are exact multiples of 16. Keep the resident origin stable across
    // ordinary camera crossings, but keep bounds near zero for frustum tests.
    private boolean nearAnchor(FrameInput f) {
        return resident.capacity() != 0 && Math.abs(f.sectionX()*16-x) <= 512
                && Math.abs(f.sectionY()*16-y) <= 512 && Math.abs(f.sectionZ()*16-z) <= 512;
    }

    public Vector3f prepare(FrameInput f, VisibleSections list, Counters stats) {
        LayerChanges changes = list.changes(layer);
        boolean keep = nearAnchor(f);
        if (!keep || version != changes.revision()) {
            try {
                if (!keep || !patch(list, changes, stats)) remap(f,list,stats,keep);
                version = changes.applied();
            } catch (RuntimeException | Error failure) {
                version = -1;
                resident.invalidate();
                throw failure;
            }
        } else stats.reused++;
        int ox = f.sectionX()*16, oy = f.sectionY()*16, oz = f.sectionZ()*16;
        originShift.set(ox-x,oy-y,oz-z);
        return eye.set((float)(f.x()-ox),(float)(f.y()-oy),(float)(f.z()-oz));
    }

    private boolean patch(VisibleSections list, LayerChanges changes, Counters stats) {
        int count = changes.editsSince(version);
        if (count == 0 || size < count * 4) return false;
        int index = layer.ordinal();
        // The resident order, page bindings and index width must still be valid.
        // Validate all edits before touching the first resident row.
        for (int i = 0; i < count; i++) {
            Section section = list.get(changes.row(i));
            int slot = slots[section.row];
            Group g = groupOf[slot];
            var primary=section.mesh.primary(index);
            var secondary=section.mesh.secondary(index);
            if (secondaryGeneration[section.row] != (secondary==null ? 0 : secondary.generation)
                    || g.page != primary.page(index)
                    || (g.output != null && !narrowIndices(primary.count[index]))) return false;
            edits[i] = slot;
        }
        scratch.clear();
        for (int i = 0; i < count; i++) {
            int row = edits[i];
            var section = list.get(changes.row(i));
            var group = groupOf[row];
            var primary=section.mesh.primary(index);
            resident.replaced(row,primary.generation,group.narrow);
            write(section,primary,row,group);
        }
        Arrays.sort(edits, 0, count);
        if (bounds != null || faces != null) glMemoryBarrier(GL_BUFFER_UPDATE_BARRIER_BIT);
        for (int i = 0; i < count;) {
            int first = edits[i++];
            int end = first + 1;
            while (i < count && edits[i] == end) {
                i++;
                end++;
            }
            transfer(first,end,false);
        }
        if (bounds != null) visibility.patched();
        if (faces != null) {
            ranges.edits(edits,count);
            faces.patched(count);
        }
        stats.tablePatches++;
        stats.patchedRows += count;
        stats.tableBytes += (long)count * (stride + (bounds == null ? 0 : 32));
        return true;
    }

    private void transfer(int first, int end, boolean positions) {
        int capacity = resident.capacity();
        commands.update((long)first*stride, scratch.clear().position(first*stride).limit(end*stride));
        if (positions) {
            int offset = capacity * stride;
            origins.update((long)first*12, scratch.clear().position(offset + first*12).limit(offset + end*12));
        }
        if (bounds != null) {
            int offset = capacity * (stride + 12);
            bounds.update((long)first*32, scratch.clear().position(offset + first*32).limit(offset + end*32));
        }
    }

    private void remap(FrameInput f, VisibleSections list, Counters stats, boolean keep) {
        var rows = list.layer(layer);
        int material=layer.ordinal();
        if (slots.length < rows.length()) {
            slots = new int[Integer.highestOneBit(rows.length()) * 2];
            secondaryGeneration = new long[slots.length];
        }
        if (!keep) {
            x = f.sectionX()*16;
            y = f.sectionY()*16;
            z = f.sectionZ()*16;
        }
        positionTails = false;
        for (int i = 0; i < used; i++) {
            groups[i].page = null;
            groups[i].output = null;
        }
        used = 0;
        boolean ordered = layer == Layer.TRANSLUCENT || layer == Layer.TRIPWIRE;
        size = 0;
        if (layer == Layer.TRANSLUCENT) {
            // The sorted index stream already joins both parts into one range.
            size = rows.cardinality();
        } else {
            for (int i = rows.nextSetBit(0); i >= 0; i = rows.nextSetBit(i+1)) {
                Slice mesh = list.get(i).mesh;
                Slice extra = mesh.secondary(material);
                secondaryGeneration[i] = extra == null ? 0 : extra.generation;
                size += extra == null ? 1 : 2;
                if (!ordered) {
                    if (extra != null) add(extra,material,~i);
                    add(mesh.primary(material),material,i);
                }
            }
        }
        resident.begin(size, keep);
        span = size;
        if (groupOf.length < size) groupOf = new Group[resident.capacity()];
        int capacity = Math.multiplyExact(resident.capacity(), stride + 12 + (bounds == null ? 0 : 32));
        if (scratch.capacity() < capacity) scratch = MemoryUtil.memRealloc(scratch,capacity);
        scratch.clear();
        if (ordered) {
            Group g = null;
            int index = 0;
            for (int i = rows.length()-1; i >= 0; i = rows.previousSetBit(i-1)) {
                Section section = list.get(i);
                Slice extra=section.mesh.secondary(material);
                if (extra!=null) {
                    if (g==null || g.page!=extra.page(material)) g=group(extra.page(material),index);
                    map(section,extra,index++,g);
                    g.count++;
                }
                Slice primary=section.mesh.primary(material);
                if (g==null || g.page!=primary.page(material)) g=group(primary.page(material),index);
                slots[section.row] = index;
                map(section,primary,index++,g);
                g.count++;
            }
        } else {
            // Fill the resident table one page at a time without rescanning layer membership.
            int next = 0;
            for (int i = 0; i < used; i++) {
                Group g = groups[i];
                // The optional frustum compute pass indexes a dense table. Face filtering
                // and MDI instead consume each page's exact [first, first + count) range.
                if (bounds == null) {
                    int spare=resident.capacity()-span, shift=g.previousCount-g.count;
                    int start;
                    if (g.previousCount!=0 && shift!=0 && g.first+shift>=next) {
                        int key=g.rows[Math.max(0,-shift)];
                        Slice mesh=list.get(key<0 ? ~key : key).mesh;
                        Slice overlap=key<0 ? mesh.secondary(material) : mesh.primary(material);
                        start=resident.align(next,g.first,spare,shift,overlap.generation,g.narrow);
                    } else start=resident.pageStart(next,g.first,spare);
                    span += start-next;
                    next = start;
                }
                g.first = next;
                for (int j = 0; j < g.count; j++) {
                    int key = g.rows[j];
                    int row = key < 0 ? ~key : key;
                    Section section = list.get(row);
                    // A secondary range can live on a later page than the primary.
                    if (key >= 0) slots[row] = next;
                    var slice = key < 0 ? section.mesh.secondary(material) : section.mesh.primary(material);
                    map(section,slice,next++,g);
                }
            }
        }
        if (size == 0) return;
        for (int i=0; i<used; i++) {
            Group g=groups[i];
            // All rows in one MDI call have the same index type. A large outlier keeps
            // the entire page run on its original sequential uint indices.
            g.output=g.narrow ? g.page.faceStorage() : null;
            g.vao=g.page.array(layer.ordinal(),origins.id(),g.output);
        }
        int count = resident.plan(ranges);
        if (count == span) {
            // Orphan on a complete replacement. Capacity is independent of the
            // live row count so growth within this page does not move other arrays.
            int limit = resident.capacity();
            commands.allocate((long)limit*stride);
            origins.allocate((long)limit*12);
            if (bounds != null) bounds.allocate((long)limit*32);
            transfer(0,span,true);
            if (faces != null) faces.uploaded();
            if (bounds != null) visibility.uploaded();
            stats.tableRebuilds++;
        } else {
            if (count > 0) {
                if (bounds != null || faces != null) glMemoryBarrier(GL_BUFFER_UPDATE_BARRIER_BIT);
                for (int i=0;i<ranges.size();i++) transfer(ranges.start(i),ranges.end(i),true);
                stats.splitTableTransfers+=ranges.size()-1;
                if (faces != null) faces.remapped(count);
                if (bounds != null) visibility.patched();
            }
            // A shorter, otherwise identical table only changes the MDI draw count.
            stats.tableRemaps++;
            stats.retainedTableRows += size-count;
            // A coalesced transfer can straddle a gap. Its bytes count, but it
            // didn't replace a live draw in that gap.
            if (span != size && count > 0) {
                for (int i=1;i<used;i++) {
                    int from=groups[i-1].first+groups[i-1].count, to=groups[i].first;
                    if (from==to) continue;
                    for (int j=0;j<ranges.size();j++) {
                        stats.retainedTableRows += Math.max(0,Math.min(to,ranges.end(j))-Math.max(from,ranges.start(j)));
                    }
                }
            }
        }
        if (bounds != null) draws = new GpuIndexedDrawCuller.Draws(commands,0L,size,stride);
        stats.tableBytes += (long)count * (stride + 12 + (bounds == null ? 0 : 32));
        resident.commit(span);
    }

    static boolean narrowIndices(int count) {
        // Avoid index 65535 even if fixed primitive restart was left enabled by a caller.
        return count <= 16383 * 6 && java.nio.ByteOrder.nativeOrder()==java.nio.ByteOrder.LITTLE_ENDIAN;
    }

    private void add(Slice mesh, int material, int row) {
        TerrainPage page=mesh.page(material);
        // Other layers may visit these pages in another order. Accept a hint only
        // after verifying the page identity in this remap's active group prefix.
        int index = page.groupHint();
        Group g;
        if (index < used && groups[index].page == page) g = groups[index];
        else {
            page.groupHint(used);
            g = group(page,-1);
        }
        if (g.narrow && !narrowIndices(mesh.count[material])) g.narrow=false;
        g.append(row);
    }

    private void map(Section section, Slice mesh, int row, Group group) {
        groupOf[row] = group;
        if (resident.map(row,mesh.generation,group.narrow)) write(section,mesh,row,group);
        else if ((mesh.positionTails & 1<<layer.ordinal()) != 0) group.tails = positionTails = true;
    }

    private void write(Section section, Slice s, int row, Group group) {
        int layerIndex = layer.ordinal();
        // A patch may add outliers to a previously direct group. A stale true is safe until rebuild.
        if ((s.positionTails & 1<<layerIndex) != 0) group.tails = positionTails = true;
        scratch.position(row*stride).putInt(s.count[layerIndex]).putInt(1).putInt(s.first(layerIndex))
                .putInt(s.base[layerIndex]).putInt(row);
        if (faces != null) scratch.putInt(s.count[layerIndex]).putInt((int)s.generation).putInt((int)(s.generation >>> 32));
        float dx = section.x*16-x, dy = section.y*16-y, dz = section.z*16-z;
        scratch.position(resident.capacity()*stride+row*12).putFloat(dx).putFloat(dy).putFloat(dz);
        if (bounds != null) {
            scratch.position(resident.capacity()*(stride+12)+row*32)
                    .putFloat(dx+s.bounds.minX-.04f).putFloat(dy+s.bounds.minY-.04f).putFloat(dz+s.bounds.minZ-.04f).putFloat(0)
                    .putFloat(dx+s.bounds.maxX+.04f).putFloat(dy+s.bounds.maxY+.04f).putFloat(dz+s.bounds.maxZ+.04f).putFloat(0);
        }
    }

    public void prepareCull(WorldGraph graph, FrameInput frame) {
        if (faces != null && size > 0) {
            faces.request(frame, graph.view(), graph.projection(), x, y, z);
            graph.withCulling(faces);
        }
        if (bounds == null || size == 0) return;
        visibility.matrix().set(graph.projection()).mul(graph.view())
                .translate((float)(x-frame.x()),(float)(y-frame.y()),(float)(z-frame.z()));
        graph.withCulling(visibility);
    }

    public boolean needsUpdate() {
        return size > 0 && ((faces != null && faces.dispatch())
                || (bounds != null && visibility.operation() != CullState.Operation.REUSE));
    }

    public void cull(WorldGraph graph, CommandBuffer cmd, GpuIndexedDrawCuller culler, Counters stats) {
        if (faces != null && faces.dispatch()) filterFaces(graph,cmd,stats);
        if (bounds == null || visibility.operation() == CullState.Operation.REUSE) return;
        stats.cullDispatches++;
        switch (visibility.operation()) {
            case REUSE -> { }
            case SHOW_ALL -> culler.recordShowAll(cmd,draws);
            case CULL -> culler.recordCull(cmd,bounds,0L,draws,visibility.matrix(),
                    GpuIndexedDrawCuller.ClipDepth.NEGATIVE_ONE_TO_ONE);
        }
    }

    private void filterFaces(WorldGraph graph, CommandBuffer cmd, Counters stats) {
        var program = graph.programs().faceFilter();
        if (!faces.filtered()) stats.faceFallbacks++;
        cmd.memoryBarrier(GL_SHADER_STORAGE_BARRIER_BIT)
                .bindShader(program)
                .bindStorageBuffer(1, commands, 0, commands.sizeBytes())
                .bindStorageBuffer(2, origins, 0, origins.sizeBytes())
                .setUniformVec3(program, "EyeCell", faces.eyeCell)
                .setUniformInt(program, "AllowCulling", faces.filtered() ? 1 : 0);
        boolean partial=faces.partialCount()>0;
        if (!partial) ranges.full(span);
        else if (faces.remapped()) stats.faceRemapUpdates++;
        else stats.facePatchUpdates++;
        for (int i=0;i<used;i++) {
            Group g=groups[i];
            int drawn=0,limit=g.first+g.count;
            for (int k=0;k<ranges.size();k++) {
                int first=Math.max(g.first,ranges.start(k));
                int end=Math.min(limit,ranges.end(k));
                if (first>=end) continue;
                if (drawn==0 && g.output!=null) {
                    var v=g.output.vertices();
                    var e=g.output.indices();
                    cmd.bindStorageBuffer(3,v,0,v.sizeBytes())
                            .bindStorageBuffer(4,e,0,e.sizeBytes())
                            .setUniformInt(program,"CacheStart",g.output.metadataStart())
                            .trySetUniformInt(program,"DirectionStart",g.output.directionStart())
                            .setUniformInt(program,"VertexWords",g.output.vertexWords());
                }
                drawn+=end-first;
                if (g.output==null) continue;
                for (int row=first;row<end;row+=65535) {
                    cmd.setUniformInt(program,"FirstDraw",row).dispatchCompute(Math.min(end-row,65535),1,1);
                    stats.faceDispatches++;
                }
            }
            if (g.output!=null) stats.faceRows+=drawn;
            else if (drawn>0) stats.faceFallbacks++;
            if (partial) stats.faceSkippedRows+=g.count-drawn;
        }
        // Core derives the command barrier from the compute writer and indirect reader.
        // Index fetch and the next use of the private face cache still need their own visibility.
        cmd.memoryBarrier(GL_ELEMENT_ARRAY_BARRIER_BIT | GL_SHADER_STORAGE_BARRIER_BIT);
    }

    public void draw(CommandBuffer cmd, Counters stats) {
        if (faces != null && !faces.dispatch()) stats.faceReuses++;
        if (bounds != null && visibility.operation() == CullState.Operation.REUSE) stats.cullReuses++;
        for (int i = 0; i < used; i++) {
            Group g = groups[i];
            if (g.tails) {
                var source = g.page.positionBuffer();
                cmd.bindStorageBuffer(1,source,0,source.sizeBytes());
            }
            var type = g.output==null ? IndexedDraw.IndexType.UINT32 : IndexedDraw.IndexType.UINT16;
            cmd.bindVertexArray(g.vao).multiDrawIndexedIndirect(IndexedDraw.Topology.TRIANGLES,
                    type,commands,(long)stride*g.first,g.count,stride);
        }
        stats.drawGroups += used;
        stats.indexedDraws += size;
    }

    @Override public void close() {
        commands.close();
        origins.close();
        if (bounds != null) bounds.close();
        MemoryUtil.memFree(scratch);
    }
}
