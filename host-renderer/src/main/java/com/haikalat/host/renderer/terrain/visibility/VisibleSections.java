package com.haikalat.host.renderer.terrain.visibility;

import com.haikalat.host.renderer.api.asset.Layer;
import com.haikalat.host.renderer.api.input.Cell.Face;
import com.haikalat.host.renderer.api.input.FrameInput;
import com.haikalat.host.renderer.diagnostics.Counters;
import com.haikalat.host.renderer.scene.Frustum;
import com.haikalat.host.renderer.terrain.mesh.SectionMesh;
import com.haikalat.host.renderer.terrain.section.Section;
import com.haikalat.host.renderer.terrain.section.SectionStore;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import org.joml.Matrix4f;
import java.util.BitSet;
import java.util.Comparator;
import java.util.function.Consumer;
import java.util.function.LongConsumer;

/** One ordered traversal for all consumers. Mesh publication updates one row of the layer index. */
public final class VisibleSections {
    private byte[] horizontal = new byte[0];
    private int width;
    private final ObjectArrayList<Section> reachable = new ObjectArrayList<>();
    private final ObjectArrayList<Section> firstDraw = new ObjectArrayList<>();
    private final ObjectArrayList<Section> visible = new ObjectArrayList<>();
    private final BitSet[] layers = new BitSet[Layer.COUNT];
    private final BitSet localEntities = new BitSet(), rendered = new BitSet();
    private final BitSet dirty = new BitSet();
    private final LayerChanges[] revisions = new LayerChanges[Layer.COUNT];
    private final Matrix4f view = new Matrix4f(), projection = new Matrix4f();
    private final Consumer<Section> publication = this::published;
    private final Counters counts;
    private final SightLines lines = new SightLines();
    private final Frustum.Window window = new Frustum.Window();
    private final BitSet selected = new BitSet();
    private int[] edge = new int[512];
    private int edgeCount, changedLayers;
    private int changedFrom = Integer.MAX_VALUE;
    private boolean anchored;
    private int epoch, changes = -1, radius, cx, cy, cz;
    private double x, y, z;
    private boolean smart;

    public VisibleSections(Counters counts) {
        this.counts = counts;
        for (int i = 0; i < layers.length; i++) {
            layers[i] = new BitSet();
            revisions[i] = new LayerChanges();
        }
    }

    public int size() { return visible.size(); }
    public int rendered() { return rendered.cardinality(); }
    public Section get(int i) { return visible.get(i); }
    /** Dirty rows include work in flight until its exact revision has been published. */
    public int nextDirty(int from) { return dirty.nextSetBit(from); }
    /** The scheduler can miss an update when a view aborts. Retain the earliest edit until consumed. */
    public int takeChangedRows() {
        int from = changedFrom;
        changedFrom = Integer.MAX_VALUE;
        return from;
    }
    public void invalidated(Section section) {
        if (section.row >= 0) dirty.set(section.row);
    }
    public BitSet layer(Layer layer) { return layers[layer.ordinal()]; }
    public LayerChanges changes(Layer layer) { return revisions[layer.ordinal()]; }
    public void invalidate() { changes = -1; }
    public boolean current(SectionStore store) {
        return changes == store.changes() && !store.pendingArrivals();
    }

    public boolean update(SectionStore store, FrameInput f, Frustum frustum) {
        boolean recompute = changes != store.changes() || cx != f.sectionX() || cy != f.sectionY()
                || cz != f.sectionZ() || radius != f.radius() || smart != f.smartCulling()
                || smart && !lines.sameRegion(f);
        int retained = 0;
        boolean sameView = x == f.x() && y == f.y() && z == f.z()
                && view.equals(f.view()) && projection.equals(f.projection());
        if (recompute) {
            // Smart culling from an existing eye cell follows only monotone paths.
            // Any change to sample positions, root, or traversal mode requires a fresh flood.
            int restart = changes != -1 && smart && f.smartCulling() && lines.at(f)
                    ? store.restartDepth(changes) : 0;
            cx = f.sectionX(); cy = f.sectionY(); cz = f.sectionZ();
            smart = f.smartCulling();
            if (radius != f.radius()) resize(f.radius());
            retained = traverse(store,f,restart);
            store.traversed(cy,publication);
            changes = store.changes();
            counts.traversals++;
        } else if (sameView) {
            return false;
        }
        x=f.x(); y=f.y(); z=f.z();
        view.set(f.view()); projection.set(f.projection());
        int unchanged = sameView ? retained : 0;
        if (!select(frustum, recompute, unchanged)) return false;

        // The retained traversal prefix has identical identities and selection bits. Its last
        // selected cell tells us exactly where its rows end, without recounting any earlier bit.
        int last = selected.previousSetBit(unchanged-1);
        int kept = last < 0 ? 0 : reachable.get(last).row + 1;
        int old = visible.size();
        int bit = selected.nextSetBit(unchanged);
        while (bit >= 0 && kept < old && visible.get(kept) == reachable.get(bit)) {
            kept++;
            bit = selected.nextSetBit(bit+1);
        }
        if (bit < 0 && kept == old) return false;
        changedFrom = Math.min(changedFrom, kept);
        for (int i = kept; i < old; i++) visible.get(i).row = -1;
        visible.size(kept);
        localEntities.clear(kept,old);
        rendered.clear(kept,old);
        dirty.clear(kept,old);
        int affected = 0;
        for (int i = 0; i < layers.length; i++) {
            if (layers[i].length() > kept) affected |= 1 << i;
            layers[i].clear(kept,old);
        }
        for (; bit >= 0; bit = selected.nextSetBit(bit+1)) {
            Section section = reachable.get(bit);
            section.row = visible.size();
            visible.add(section);
            if (section.dirty) dirty.set(section.row);
            if (section.mesh != null || section.local.length != 0) index(section,false);
        }
        for (int i = 0; i < layers.length; i++) {
            if (layers[i].length() > kept || (affected & 1 << i) != 0)
                revisions[i].reordered((changedLayers & 1 << i) != 0);
        }
        counts.visibleUpdates++;
        return true;
    }

    private boolean select(Frustum frustum, boolean recompute, int retained) {
        if (recompute) {
            // Moving or newly built cells have invalidated the traversal. Only prepare the
            // incremental window once the order survives beyond a single frame.
            anchored = false;
            changedLayers = -1;
            if (retained < selected.length()) selected.clear(retained,selected.length());
            for (int i = retained; i < reachable.size(); i++) {
                var s = reachable.get(i);
                if (frustum.section(s.x,s.y,s.z)) selected.set(i);
            }
            return true;
        }
        boolean changed = false;
        changedLayers = 0;
        if (!anchored || !window.covers(frustum)) {
            anchored = true;
            window.anchor(frustum);
            edgeCount = 0;
            for (int i = 0; i < reachable.size(); i++) {
                var s = reachable.get(i);
                changed |= selectOne(frustum, i, s);
                if (window.nearEdge(s.x,s.y,s.z)) {
                    if (edgeCount == edge.length) edge = java.util.Arrays.copyOf(edge, edge.length * 2);
                    edge[edgeCount++] = i;
                }
            }
        } else {
            for (int j = 0; j < edgeCount; j++) {
                int i = edge[j];
                changed |= selectOne(frustum, i, reachable.get(i));
            }
        }
        return changed;
    }

    private boolean selectOne(Frustum frustum, int row, Section s) {
        boolean inside = frustum.section(s.x, s.y, s.z);
        if (inside == selected.get(row)) return false;
        selected.set(row, inside);
        if (s.mesh != null) {
            for (int layer = 0; layer < layers.length; layer++) {
                if (s.mesh.count[layer] != 0) changedLayers |= 1 << layer;
            }
        }
        return true;
    }

    private int firstAtDepth(int depth) {
        int lo = 0, hi = reachable.size();
        while (lo < hi) {
            int mid = (lo+hi) >>> 1;
            Section s = reachable.get(mid);
            int d = Math.abs(s.x-cx)+Math.abs(s.y-cy)+Math.abs(s.z-cz);
            if (d < depth) lo = mid+1;
            else hi = mid;
        }
        return lo;
    }

    /** A changed exit at depth D cannot affect entrances at depth D or earlier.
     * Replay that frontier, preserving its exact order, then discover all later rows anew. */
    private int traverse(SectionStore store, FrameInput f, int restart) {
        int start = 0, retained = 0;
        Section eye = store.find(cx,cy,cz);
        boolean resume = restart > 0 && eye != null && !reachable.isEmpty() && reachable.get(0) == eye;
        int stamp = epoch;
        if (resume) {
            start = firstAtDepth(restart);
            retained = start == reachable.size() ? start : firstAtDepth(restart+1);
        }
        if (resume && retained > reachable.size()/2) {
            // Same camera, root, depth ordering and sample locations. Clear the shorter
            // suffix in both visit tables, including cells removed from the column store.
            for (int i = retained; i < reachable.size(); i++) {
                Section s = reachable.get(i);
                s.visit = stamp-1;
                lines.forget(s);
            }
        } else {
            if (smart) lines.begin(f);
            stamp = ++epoch;
            for (int i = 0; i < retained; i++) {
                Section s = reachable.get(i);
                s.visit = stamp;
                lines.visit(s);
            }
        }
        reachable.size(retained);
        if (resume) {
            counts.resumedTraversals++;
            counts.retainedRows += start;
        } else if (eye != null) {
            discover(eye,stamp,63,0);
        } else {
            int y = Math.clamp(cy, f.minSection(), f.maxSection()-1);
            for (int z = cz-radius; z <= cz+radius; z++) {
                for (int x = cx-radius; x <= cx+radius; x++) {
                    if (!within(x-cx,z-cz,radius)) continue;
                    Section s = store.find(x,y,z);
                    if (s != null) {
                        int entry = cy < y ? Face.DOWN.bit : cy > y ? Face.UP.bit : 63;
                        int blocked = entry==63 ? 0 : entry;
                        if (x!=cx) blocked |= x<cx ? Face.EAST.bit : Face.WEST.bit;
                        if (z!=cz) blocked |= z<cz ? Face.SOUTH.bit : Face.NORTH.bit;
                        discover(s,stamp,entry,blocked);
                    }
                }
            }
            reachable.sort(Comparator.comparingDouble(s -> s.distance(f.x(),f.y(),f.z())));
        }
        expand(store,eye,stamp,start);
        counts.expandedRows += reachable.size()-start;
        return retained;
    }

    private void expand(SectionStore store, Section eye, int stamp, int start) {
        for (int i=start; i<reachable.size(); i++) {
            Section from = reachable.get(i);
            // Monotone paths cannot turn back behind the viewer. Every possible source of a cell
            // is one BFS depth earlier, so coalesce entrances before expanding that cell once.
            int available = !smart || from==eye ? 63 : open(from.connectivity, from.entrances) & ~from.blockedDirections;
            if (available==0) continue;
            if (smart && (Math.abs(from.x-cx)>=4 || Math.abs(from.y-cy)>=4 || Math.abs(from.z-cz)>=4)) {
                available = lines.outgoing(from,available,cx,cy,cz);
                if (available==0) continue;
            }
            int x=from.x, y=from.y, z=from.z, blocked=from.blockedDirections;
            // Preserve discovery order. A root outside the world uses the full height.
            if ((available & Face.DOWN.bit)!=0 && (eye==null || y>cy-radius))
                enter(store.find(x,y-1,z),stamp,Face.UP.bit,blocked);
            if ((available & Face.UP.bit)!=0 && (eye==null || y<cy+radius))
                enter(store.find(x,y+1,z),stamp,Face.DOWN.bit,blocked);
            available &= horizontal[(z-cz+radius)*width+x-cx+radius];
            if ((available & Face.NORTH.bit)!=0) enter(store.find(x,y,z-1),stamp,Face.SOUTH.bit,blocked);
            if ((available & Face.SOUTH.bit)!=0) enter(store.find(x,y,z+1),stamp,Face.NORTH.bit,blocked);
            if ((available & Face.WEST.bit)!=0) enter(store.find(x-1,y,z),stamp,Face.EAST.bit,blocked);
            if ((available & Face.EAST.bit)!=0) enter(store.find(x+1,y,z),stamp,Face.WEST.bit,blocked);
        }
    }

    private void enter(Section to, int stamp, int entry, int blocked) {
        if (to == null) return;
        if (to.visit != stamp) discover(to,stamp,entry,blocked|entry);
        else to.entrances |= entry;
    }

    // The circular cutoff depends on relative X/Z only. Share it across heights and camera moves.
    private void resize(int r) {
        radius = r;
        width = 2*r+1;
        horizontal = new byte[Math.multiplyExact(width,width)];
        for (int z=-r; z<=r; z++) {
            for (int x=-r; x<=r; x++) {
                horizontal[(z+r)*width+x+r] = (byte)((within(x-1,z,r) ? Face.WEST.bit : 0)
                        | (within(x+1,z,r) ? Face.EAST.bit : 0) | (within(x,z-1,r) ? Face.NORTH.bit : 0)
                        | (within(x,z+1,r) ? Face.SOUTH.bit : 0));
            }
        }
    }

    private static boolean within(int x, int z, int r) {
        int a = Math.max(0, Math.abs(x)-1), b = Math.max(0,Math.abs(z)-1);
        return a*a+b*b < r*r;
    }

    private void discover(Section s, int stamp, int entries, int blocked) {
        if (smart) lines.visit(s);
        s.visit = stamp;
        s.entrances = entries;
        s.blockedDirections = blocked;
        reachable.add(s);
    }

    static int open(long connectivity, int sources) {
        if (connectivity == 0 || sources == 0) return 0;
        if (connectivity == SectionMesh.OPEN) return 63;
        int result = 0;
        for (int bits = sources; bits != 0; bits &= bits-1) {
            result |= (int)(connectivity >>> (6 * Integer.numberOfTrailingZeros(bits)));
        }
        return result & 63;
    }

    private void published(Section s) {
        dirty.clear(s.row);
        if (s.mesh != null || rendered.get(s.row)) index(s,true);
        else localEntities.set(s.row,s.local.length > 0);
    }

    private void index(Section s, boolean replacement) {
        rendered.set(s.row,s.mesh != null);
        for (int layer = 0; layer < layers.length; layer++) {
            boolean present = s.mesh != null && s.mesh.count[layer] > 0;
            if (replacement) revisions[layer].replace(s.row,layers[layer].get(s.row),present);
            layers[layer].set(s.row, present);
        }
        localEntities.set(s.row,s.local.length > 0);
        if (s.readyAt != 0 && s.mesh != null) firstDraw.add(s);
    }

    /** Mark the first successful frame submission, never just admission to the visibility list. */
    public void submitted() {
        if (firstDraw.isEmpty()) return;
        long now = System.nanoTime();
        for (int i = 0; i < firstDraw.size(); i++) {
            var section = firstDraw.get(i);
            if (section.row < 0 || section.mesh == null || section.readyAt == 0) continue;
            counts.firstVisible.add(now - section.readyAt);
            if (section.captureAt!=0) counts.afterCaptureStart.add(now - section.captureAt);
            section.readyAt = 0;
            section.captureAt = 0;
        }
        firstDraw.clear();
    }

    public void blockEntities(LongConsumer out) {
        for (int i = localEntities.nextSetBit(0); i >= 0; i = localEntities.nextSetBit(i+1)) {
            for (long pos : visible.get(i).local) out.accept(pos);
        }
    }
}
