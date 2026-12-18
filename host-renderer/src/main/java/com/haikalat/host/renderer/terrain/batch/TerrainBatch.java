package com.haikalat.host.renderer.terrain.batch;

import com.haikalat.host.renderer.api.asset.Layer;
import com.haikalat.host.renderer.api.input.FrameInput;
import com.haikalat.host.renderer.diagnostics.Counters;
import com.haikalat.host.renderer.graph.WorldGraph;
import com.haikalat.host.renderer.graph.pipeline.CullState;
import com.haikalat.host.renderer.terrain.section.Section;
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
import java.util.IdentityHashMap;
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
    private final IdentityHashMap<TerrainPage,Group> byPage = new IdentityHashMap<>();
    private Group[] groups = new Group[32];
    private int[] slots = new int[0];
    private Group[] groupOf = new Group[0];
    private final int[] edits = new int[LayerChanges.MAX_PATCHES];
    private final ResidentRows resident = new ResidentRows();
    private final TableRanges ranges=new TableRanges();
    private int used, size, x, y, z;
    private boolean positionTails;
    private ByteBuffer scratch = MemoryUtil.memAlloc(8192);
    private long version = -1;
    private GpuIndexedDrawCuller.Draws draws;

    private static final class Group {
        TerrainPage page;
        TerrainPage.FaceStorage output;
        boolean narrow, tails;
        int vao, first, count;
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
        g.first = first;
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
            if (g.page != section.mesh.page(index)
                    || (g.output != null && !narrowIndices(section.mesh.count[index]))) return false;
            edits[i] = slot;
        }
        scratch.clear();
        for (int i = 0; i < count; i++) {
            int row = edits[i];
            var section = list.get(changes.row(i));
            var group = groupOf[row];
            resident.replaced(row, section.mesh.generation, group.narrow);
            write(section,row,group);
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
        size = rows.cardinality();
        resident.begin(size, keep);
        if (!keep) {
            x = f.sectionX()*16;
            y = f.sectionY()*16;
            z = f.sectionZ()*16;
        }
        if (slots.length < rows.length()) slots = new int[Integer.highestOneBit(rows.length()) * 2];
        if (groupOf.length < size) groupOf = new Group[resident.capacity()];
        int capacity = Math.multiplyExact(resident.capacity(), stride + 12 + (bounds == null ? 0 : 32));
        if (scratch.capacity() < capacity) scratch = MemoryUtil.memRealloc(scratch,capacity);
        scratch.clear();
        positionTails = false;
        byPage.clear();
        for (int i = 0; i < used; i++) {
            groups[i].page = null;
            groups[i].output = null;
        }
        used = 0;
        if (layer == Layer.TRANSLUCENT || layer == Layer.TRIPWIRE) {
            Group g = null;
            int index = 0;
            for (int i = rows.length()-1; i >= 0; i = rows.previousSetBit(i-1)) {
                Section section = list.get(i);
                if (g == null || g.page != section.mesh.page(layer.ordinal())) g = group(section.mesh.page(layer.ordinal()),index);
                map(section,index++,g);
                g.count++;
            }
        } else {
            // Stable within each page. One MDI per page for the three opaque layers.
            for (int i = rows.nextSetBit(0); i >= 0; i = rows.nextSetBit(i+1)) {
                var mesh = list.get(i).mesh;
                TerrainPage page = mesh.page(layer.ordinal());
                Group g = byPage.get(page);
                if (g == null) byPage.put(page,g = group(page,0));
                if (g.narrow && !narrowIndices(mesh.count[layer.ordinal()])) g.narrow=false;
                g.count++;
            }
            int start = 0;
            for (int i = 0; i < used; i++) {
                Group g = groups[i];
                g.first = start;
                start += g.count;
                g.count = 0;
            }
            for (int i = rows.nextSetBit(0); i >= 0; i = rows.nextSetBit(i+1)) {
                Section section = list.get(i);
                Group g = byPage.get(section.mesh.page(layer.ordinal()));
                map(section,g.first+g.count++,g);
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
        if (count == size) {
            // Orphan on a complete replacement. Capacity is independent of the
            // live row count so growth within this page does not move other arrays.
            int limit = resident.capacity();
            commands.allocate((long)limit*stride);
            origins.allocate((long)limit*12);
            if (bounds != null) bounds.allocate((long)limit*32);
            transfer(0,size,true);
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
        }
        if (bounds != null) draws = new GpuIndexedDrawCuller.Draws(commands,0L,size,stride);
        stats.tableBytes += (long)count * (stride + 12 + (bounds == null ? 0 : 32));
        resident.commit(size);
    }

    static boolean narrowIndices(int count) {
        // Avoid index 65535 even if fixed primitive restart was left enabled by a caller.
        return count <= 16383 * 6 && java.nio.ByteOrder.nativeOrder()==java.nio.ByteOrder.LITTLE_ENDIAN;
    }

    private void map(Section section, int row, Group group) {
        slots[section.row] = row;
        groupOf[row] = group;
        if (resident.map(row, section.mesh.generation, group.narrow)) write(section,row,group);
        else if ((section.mesh.positionTails & 1<<layer.ordinal()) != 0) group.tails = positionTails = true;
    }

    private void write(Section section, int row, Group group) {
        int layerIndex = layer.ordinal();
        var s = section.mesh;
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
        if (!partial) ranges.full(size);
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
