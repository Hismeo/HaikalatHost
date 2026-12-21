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

    // A power-of-two ring keeps overlapping world coordinates in the same slots.
    private static final int PADDING = 2;
    private Section[][] columns = new Section[1][];
    private int mask, used;
    private SectionInput.ColumnWindow window;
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
    /** True if this load invalidated a still resident column. */
    public boolean loaded(int x, int z) {
        boolean replaced = false;
        if (window != null) {
            // The source may have replaced an existing column, or reused a cache slot
            // outside its old range without issuing a separate unload.
            if (!window.covers(x,z,0)) update = true;
            replaced = column(x,z) != null;
            if (replaced) unload(x,z);
        }
        arrivals.add(Cell.column(x,z));
        return replaced;
    }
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
        var column = column(x,z);
        if (column == null) return;
        int last = Math.min(top-1,toY);
        for (int y = Math.max(min,fromY); y <= last; y++) visit.accept(column[y-min]);
    }

    public Section find(int x, int y, int z) {
        if (y < min || y >= top) return null;
        var column = column(x,z);
        return column == null ? null : column[y-min];
    }

    private int slot(int x, int z) { return (z & mask) * (mask+1) + (x & mask); }

    private Section[] column(int x,int z) {
        var entries = columns[slot(x,z)];
        return entries != null && entries[0].x == x && entries[0].z == z ? entries : null;
    }

    public boolean synchronize(FrameInput f, SectionInput source) {
        var next = source.columnWindow();
        if (min != f.minSection() || top != f.maxSection()
                || window != null && (next == null || next.storage() != window.storage())) {
            clear();
            min = f.minSection();
            top = f.maxSection();
        }
        int dx=f.sectionX()-cx, dz=f.sectionZ()-cz;
        boolean same = !update && radius == f.radius();
        if (same && dx == 0 && dz == 0 && window == next) return arrivals(source);
        // If the server's query range clips either padded view, even an overlapping
        // coordinate can silently disappear or reappear. Reconcile those moves in full.
        boolean covered = same && window != null && Math.abs(dx)<=1 && Math.abs(dz)<=1
                && window.covers(cx,cz,radius+PADDING)
                && next.covers(f.sectionX(),f.sectionZ(),radius+PADDING);
        window = next;
        if (covered && dx == 0 && dz == 0) return arrivals(source);
        firstChangedDepth = 0;
        if (covered) {
            slide(source,dx,dz);
        } else {
            rebuild(f,source);
        }
        return true;
    }

    private boolean arrivals(SectionInput source) {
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

    /** Retain the trailing padding for quick reversals. A diagonal step shares one corner. */
    private void slide(SectionInput source,int dx,int dz) {
        int pad = radius + PADDING;
        Throwable failure = null;
        if (dx!=0) for (int i=-pad;i<=pad;i++)
            failure = drop(cx-dx*pad,cz+i,failure);
        if (dz!=0) for (int i=-pad;i<=pad;i++)
            if (dx==0 || i!=-dx*pad) failure = drop(cx+i,cz-dz*pad,failure);
        cx += dx;
        cz += dz;
        if (dx!=0) for (int i=-radius;i<=radius;i++) add(source,cx+dx*radius,cz+i);
        if (dz!=0) for (int i=-radius;i<=radius;i++)
            if (dx==0 || i!=dx*radius) add(source,cx+i,cz+dz*radius);
        if (!arrivals(source)) changes++;
        rethrow(failure);
    }

    private void rebuild(FrameInput f, SectionInput source) {
        arrivals.clear();
        update = false;
        cx = f.sectionX();
        cz = f.sectionZ();
        radius = f.radius();
        int pad = radius + PADDING;
        int side = Integer.highestOneBit(pad * 2) << 1;
        int count = Math.multiplyExact(side,side);
        var old = columns;
        if (count != columns.length) columns = new Section[count][];
        mask = side-1;
        used = 0;
        Throwable failure = null;
        for (int i = 0; i < old.length; i++) {
            var entries = old[i];
            if (entries == null) continue;
            var base = entries[0];
            if (Math.abs(base.x-cx)>pad || Math.abs(base.z-cz)>pad || !source.loaded(base.x,base.z)) {
                old[i] = null;
                failure = remove(entries,failure);
            } else {
                if (old != columns) columns[slot(base.x,base.z)] = entries;
                used++;
            }
        }
        for (int z = cz-radius; z <= cz+radius; z++) {
            for (int x = cx-radius; x <= cx+radius; x++) {
                add(source,x,z);
            }
        }
        changes++;
        rethrow(failure);
    }

    private void add(SectionInput source,int x,int z) {
        int slot = slot(x,z);
        if (columns[slot] != null || !source.loaded(x,z)) return;
        var column=new Section[top-min];
        var flags = queries.new Column(x, z, min, column.length);
        long open=source.knownAir(x,z,min,column.length);
        var west = column(x-1,z);
        var east = column(x+1,z);
        var north = column(x,z-1);
        var south = column(x,z+1);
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
        arrivals.remove(Cell.column(x,z));
        if (column(x,z)==null) return;
        columnChanged(x,z);
        changes++;
        rethrow(drop(x,z,null));
    }

    private Throwable drop(int x, int z, Throwable failure) {
        var entries = column(x,z);
        if (entries!=null) {
            columns[slot(x,z)] = null;
            used--;
            return remove(entries,failure);
        }
        return failure;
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
        section.installMesh(slice);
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
        window = null;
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
