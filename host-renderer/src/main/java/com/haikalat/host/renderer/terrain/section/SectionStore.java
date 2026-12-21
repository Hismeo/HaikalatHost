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
import static com.haikalat.host.renderer.terrain.lifecycle.TerrainFailures.append;
import static com.haikalat.host.renderer.terrain.lifecycle.TerrainFailures.rethrow;

/** Columns are keyed by world coordinates. Reloaded coordinates never reuse an old ticket. */
public final class SectionStore {
    /** Only the last traversal knows which entrances reached a cell. */
    public interface Traversal {
        boolean exitsChanged(Section section, long nextMask);
        void published(Section section);
    }

    // Two flat tables exchange roles when the camera crosses a column. Only references move.
    private Section[][] columns = new Section[0][], spare = new Section[0][];
    private int originX, originZ, side, used;
    private final LongOpenHashSet arrivals = new LongOpenHashSet();
    private final SectionPublication queries = new SectionPublication();
    private final ObjectLinkedOpenHashSet<Section> globals = new ObjectLinkedOpenHashSet<>();
    private final Consumer<Slice> retire;
    private Traversal traversal;
    private int min, top, cx, cz, radius, changes;
    private boolean update = true;
    private int traversalVersion, traversalY, firstChangedDepth;
    private int frustumStamp;
    private long publication;

    public SectionStore(Consumer<Slice> retire) { this.retire = retire; }
    public SectionPublication queries() { return queries; }
    public void loaded(int x, int z) { arrivals.add(Cell.column(x,z)); }
    public int changes() { return changes; }
    public int nextFrustumStamp() { return ++frustumStamp; }
    /** Conservative lower bound for the first BFS layer whose outgoing edges may have
     * changed. Valid only for the consumer of the last traversal at the same camera. */
    public int restartDepth(int version) {
        return version == traversalVersion ? Math.max(0,firstChangedDepth) : 0;
    }

    /** The same consumer that owns row numbers also maintains their material and entity indices. */
    public void traversed(int eyeY, Traversal traversal) {
        this.traversal = traversal;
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
        Throwable failure = null;
        for (int i = 0; i < columns.length; i++) {
            var entries = columns[i];
            if (entries == null) continue;
            columns[i] = null;
            var base = entries[0];
            int ix = base.x - originX, iz = base.z - originZ;
            if (ix < 0 || ix >= side || iz < 0 || iz >= side || !source.loaded(base.x,base.z)) {
                failure = remove(entries,failure);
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
        rethrow(failure);
        return true;
    }

    private void add(SectionInput source,int x,int z) {
        int slot = (z - originZ) * side + x - originX;
        if (columns[slot] != null || !source.loaded(x,z)) return;
        var column=new Section[top-min];
        var flags = queries.new Column(x, z, min, column.length);
        long open=source.knownAir(x,z,min,column.length);
        // New columns are always inside the two-column padding.
        var west = columns[slot-1];
        var east = columns[slot+1];
        var north = columns[slot-side];
        var south = columns[slot+side];
        for (int i=0;i<column.length;i++) {
            var section=column[i]=new Section(x,min+i,z,flags);
            section.link(i == 0 ? null : column[i-1], west == null ? null : west[i],
                    east == null ? null : east[i], north == null ? null : north[i],
                    south == null ? null : south[i]);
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
            changes++;
            rethrow(remove(entries,null));
        }
    }

    private Throwable remove(Section[] entries, Throwable failure) {
        entries[0].flags.remove();
        for (Section s : entries) {
            if (s.local.length != 0 || s.global.length != 0) queries.entitiesChanged();
            if (s.global.length != 0) globals.remove(s);
            Slice mesh = s.mesh;
            s.invalidate();
            if (mesh != null) failure = retire(mesh,failure);
        }
        return failure;
    }

    private Throwable retire(Slice mesh, Throwable failure) {
        try {
            retire.accept(mesh);
            return failure;
        } catch (RuntimeException | Error cleanup) {
            return append(failure,cleanup);
        }
    }

    /** Connectivity may become known sooner than the first GPU allocation.
     * It never implies that a section can be drawn or queried as compiled. */
    public void connectivity(Section section,long mask) {
        connectivity(section,mask,affectsTraversal(section,mask));
    }

    /** Run the traversal callback before changing ownership or retiring the live mesh.
     * A scheduler must recheck its ticket after this call. */
    public boolean affectsTraversal(Section section,long mask) {
        return section.connectivity!=mask && (traversal == null || traversal.exitsChanged(section,mask));
    }

    private void connectivity(Section section,long mask,boolean affected) {
        if (section.connectivity==mask) return;
        section.connectivity=mask;
        // Readiness still requires the next view to acknowledge each connectivity change.
        if (affected) {
            int depth = Math.abs(section.x-cx)+Math.abs(section.y-traversalY)+Math.abs(section.z-cz);
            firstChangedDepth = Math.min(firstChangedDepth,depth);
        }
        changes++;
    }

    public void publish(Section section, SectionMesh result, Slice slice) {
        boolean affected = affectsTraversal(section,result.connectivity());
        Slice previous = install(section,result,slice,affected);
        afterInstall(section,previous);
    }

    /** No callbacks. Returning transfers the new slice to this section and the old
     * one to the caller, which must pass it to afterInstall exactly once. */
    public Slice install(Section section, SectionMesh result, Slice slice, boolean affected) {
        Slice previous = section.mesh;
        if (section.local.length != 0 || section.global.length != 0
                || result.local().length != 0 || result.global().length != 0) queries.entitiesChanged();
        connectivity(section,result.connectivity(),affected);
        section.local = result.local();
        section.global = result.global();
        if (section.global.length != 0) globals.add(section);
        else globals.remove(section);
        section.compiled = true;
        if (section.flags != null) section.flags.set(section.y, section.row >= 0);
        section.finishBuild();
        section.publication = ++publication;
        section.readyAt = slice == null ? 0 : section.markedAt;
        section.mesh = slice;
        return previous == slice ? null : previous;
    }

    public void afterInstall(Section section, Slice previous) {
        Throwable failure = null;
        try {
            if (section.row >= 0 && traversal != null) traversal.published(section);
        } catch (RuntimeException | Error notification) {
            failure = notification;
        }
        if (previous != null) failure = retire(previous,failure);
        rethrow(failure);
    }

    public void globalEntities(LongConsumer consumer) {
        for (Section s : globals) for (long pos : s.global) consumer.accept(pos);
    }

    public void clear() {
        traversal = null;
        Throwable failure = null;
        for (int i = 0; i < columns.length; i++) {
            var entries = columns[i];
            if (entries == null) continue;
            columns[i] = null;
            failure = remove(entries,failure);
        }
        used = 0;
        arrivals.clear();
        globals.clear();
        update = true;
        firstChangedDepth = 0;
        changes++;
        rethrow(failure);
    }
}
