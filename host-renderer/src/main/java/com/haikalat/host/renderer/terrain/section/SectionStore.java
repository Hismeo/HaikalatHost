package com.haikalat.host.renderer.terrain.section;

import com.haikalat.host.renderer.api.input.Cell;
import com.haikalat.host.renderer.api.input.FrameInput;
import com.haikalat.host.renderer.api.input.SectionInput;
import com.haikalat.host.renderer.terrain.mesh.SectionMesh;
import com.haikalat.host.renderer.terrain.upload.TerrainArena.Slice;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.objects.ObjectLinkedOpenHashSet;
import java.util.function.Consumer;
import java.util.function.LongConsumer;

/** Columns are keyed by world coordinates. Reloaded coordinates never reuse an old ticket. */
public final class SectionStore {
    // Two flat tables exchange roles when the camera crosses a column. Only references move.
    private Section[][] columns = new Section[0][], spare = new Section[0][];
    private int originX, originZ, side, used;
    private final LongOpenHashSet arrivals = new LongOpenHashSet();
    private final ObjectLinkedOpenHashSet<Section> globals = new ObjectLinkedOpenHashSet<>();
    private final Consumer<Slice> retire;
    private Consumer<Section> visibleRow;
    private int min, top, cx, cz, radius, changes;
    private boolean update = true;
    private int traversalVersion, traversalY, firstChangedDepth;
    private long publication;

    public SectionStore(Consumer<Slice> retire) { this.retire = retire; }
    public void loaded(int x, int z) { arrivals.add(Cell.column(x,z)); }
    public int changes() { return changes; }
    /** Conservative lower bound for the first BFS layer whose outgoing edges may have
     * changed. Valid only for the consumer of the last traversal at the same camera. */
    public int restartDepth(int version) {
        return version == traversalVersion ? Math.max(0,firstChangedDepth) : 0;
    }

    /** The same consumer that owns row numbers also maintains their material and entity indices. */
    public void traversed(int eyeY, Consumer<Section> visibleRow) {
        this.visibleRow = visibleRow;
        traversalVersion = changes;
        traversalY = eyeY;
        firstChangedDepth = Integer.MAX_VALUE;
    }

    private void columnChanged(int x,int z) {
        // A changed column can be observed first by a predecessor immediately inside it.
        firstChangedDepth = Math.min(firstChangedDepth,Math.abs(x-cx)+Math.abs(z-cz)-1);
    }

    public boolean pendingArrivals() { return !arrivals.isEmpty(); }
    public int size() { return used * (top-min); }

    public void visitColumn(int x, int z, Consumer<Section> visit) {
        visitColumn(x,z,min,top-1,visit);
    }

    public void visitColumn(int x, int z, int fromY, int toY, Consumer<Section> visit) {
        int ix = x - originX, iz = z - originZ;
        if (ix < 0 || ix >= side || iz < 0 || iz >= side) return;
        var column = columns[iz * side + ix];
        if (column == null) return;
        int last = Math.min(top-1,toY);
        for (int y = Math.max(min,fromY); y <= last; y++) visit.accept(column[y-min]);
    }

    public Section find(int x, int y, int z) {
        if (y < min || y >= top) return null;
        int ix = x - originX, iz = z - originZ;
        if (ix < 0 || ix >= side || iz < 0 || iz >= side) return null;
        Section[] column = columns[iz * side + ix];
        return column == null ? null : column[y-min];
    }

    public boolean synchronize(FrameInput f, SectionInput source) {
        if (min != f.minSection() || top != f.maxSection()) {
            clear();
            min = f.minSection();
            top = f.maxSection();
        }
        if (!update && cx == f.sectionX() && cz == f.sectionZ() && radius == f.radius()) {
            if (arrivals.isEmpty()) return false;
            int before=used;
            for (var iterator=arrivals.iterator(); iterator.hasNext();) {
                long key=iterator.nextLong();
                int x=(int)key, z=(int)(key>>32);
                if (Math.abs(x-cx)<=radius && Math.abs(z-cz)<=radius) add(source,x,z);
            }
            arrivals.clear();
            if (before==used) return false;
            changes++;
            return true;
        }
        arrivals.clear();
        update = false;
        firstChangedDepth = 0;
        cx = f.sectionX();
        cz = f.sectionZ();
        radius = f.radius();
        originX = cx - radius - 2;
        originZ = cz - radius - 2;
        side = radius * 2 + 5;
        int count = Math.multiplyExact(side, side);
        if (spare.length != count) spare = new Section[count][];
        used = 0;
        for (int i = 0; i < columns.length; i++) {
            var entries = columns[i];
            if (entries == null) continue;
            columns[i] = null;
            var base = entries[0];
            int ix = base.x - originX, iz = base.z - originZ;
            if (ix < 0 || ix >= side || iz < 0 || iz >= side || !source.loaded(base.x,base.z)) {
                remove(entries);
            } else {
                spare[iz * side + ix] = entries;
                used++;
            }
        }
        var old = columns;
        columns = spare;
        spare = old;
        for (int z = cz-radius; z <= cz+radius; z++) {
            for (int x = cx-radius; x <= cx+radius; x++) {
                add(source,x,z);
            }
        }
        changes++;
        return true;
    }

    private void add(SectionInput source,int x,int z) {
        int slot = (z - originZ) * side + x - originX;
        if (columns[slot] != null || !source.loaded(x,z)) return;
        var column=new Section[top-min];
        long open=source.knownAir(x,z,min,column.length);
        for (int i=0;i<column.length;i++) {
            var section=column[i]=new Section(x,min+i,z);
            if (i<64 && (open & 1L<<i)!=0) section.connectivity=SectionMesh.OPEN;
        }
        columnChanged(x,z);
        columns[slot] = column;
        used++;
    }

    public void unload(int x, int z) {
        var key=Cell.column(x,z);
        arrivals.remove(key);
        int ix = x - originX, iz = z - originZ;
        if (ix < 0 || ix >= side || iz < 0 || iz >= side) return;
        int slot = iz * side + ix;
        var entries = columns[slot];
        if (entries!=null) {
            columnChanged(x,z);
            columns[slot] = null;
            used--;
            remove(entries);
            changes++;
        }
    }

    private void remove(Section[] entries) {
        for (Section s : entries) {
            if (s.global.length != 0) globals.remove(s);
            if (s.mesh != null) retire.accept(s.mesh);
            s.invalidate();
        }
    }

    /** Connectivity may become known sooner than the first GPU allocation.
     * It never implies that a section can be drawn or queried as compiled. */
    public void connectivity(Section section,long mask) {
        if (section.connectivity==mask) return;
        section.connectivity=mask;
        int depth = Math.abs(section.x-cx)+Math.abs(section.y-traversalY)+Math.abs(section.z-cz);
        firstChangedDepth = Math.min(firstChangedDepth,depth);
        changes++;
    }

    public void publish(Section section, SectionMesh result, Slice slice) {
        if (section.mesh != null) retire.accept(section.mesh);
        connectivity(section,result.connectivity());
        section.mesh = slice;
        section.local = result.local();
        section.global = result.global();
        if (section.global.length != 0) globals.add(section);
        else globals.remove(section);
        section.compiled = true;
        section.dirty = false;
        section.urgent = false;
        section.inFlight = 0;
        section.blockedAt = 0;
        section.publication = ++publication;
        section.readyAt = slice == null ? 0 : section.markedAt;
        if (section.row >= 0 && visibleRow != null) visibleRow.accept(section);
    }

    public void globalEntities(LongConsumer consumer) {
        for (Section s : globals) for (long pos : s.global) consumer.accept(pos);
    }

    public void clear() {
        visibleRow = null;
        for (int i = 0; i < columns.length; i++) {
            if (columns[i] != null) remove(columns[i]);
            columns[i] = null;
        }
        used = 0;
        arrivals.clear();
        globals.clear();
        update = true;
        firstChangedDepth = 0;
        changes++;
    }
}
