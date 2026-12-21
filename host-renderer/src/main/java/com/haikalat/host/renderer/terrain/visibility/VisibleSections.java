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
import java.util.Arrays;
import java.util.BitSet;
import java.util.Comparator;
import java.util.function.LongConsumer;

/** One ordered traversal for all consumers. Mesh publication updates one row of the layer index. */
public final class VisibleSections implements SectionStore.Traversal {
    private final TraversalBounds bounds = new TraversalBounds();
    // Each stored section enters the queue at most once. Retain its prefix in place,
    // overwrite the old suffix during traversal and clear only what actually fell out.
    private Section[] reachable = new Section[0];
    private int reached;
    private final ObjectArrayList<Section> firstDraw = new ObjectArrayList<>();
    private final ObjectArrayList<Section> visible = new ObjectArrayList<>();
    private final BitSet[] layers = new BitSet[Layer.COUNT];
    private final TranslucentRows water;
    private final BitSet localEntities = new BitSet(), rendered = new BitSet();
    private final BitSet dirty = new BitSet();
    private final LayerChanges[] revisions = new LayerChanges[Layer.COUNT];
    private final Matrix4f view = new Matrix4f(), projection = new Matrix4f();
    private final Counters counts;
    private final SightLines lines = new SightLines();
    private final Frustum.Window window = new Frustum.Window();
    private final BitSet selected = new BitSet();
    private int[] edge = new int[512];
    private int edgeCount, changedLayers;
    private int changedFrom = Integer.MAX_VALUE;
    private int pendingFrom = Integer.MAX_VALUE, pendingLayers;
    private boolean anchored;
    private int epoch, frustumStamp, changes = -1, radius, cx, cy, cz;
    private double x, y, z;
    private boolean smart;

    public VisibleSections(Counters counts) {
        this.counts = counts;
        for (int i = 0; i < layers.length; i++) {
            layers[i] = new BitSet();
            revisions[i] = new LayerChanges();
        }
        water = new TranslucentRows(visible,layer(Layer.TRANSLUCENT));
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
    public void dirtyChanged(Section section) {
        if (section.row >= 0) dirty.set(section.row,section.dirty);
    }
    public BitSet layer(Layer layer) { return layers[layer.ordinal()]; }
    public TranslucentRows water() { return water; }
    public LayerChanges changes(Layer layer) { return revisions[layer.ordinal()]; }
    public void invalidate() { changes = -1; }
    public boolean current(SectionStore store) {
        return pendingFrom == Integer.MAX_VALUE && changes == store.changes() && !store.pendingArrivals();
    }

    /** A missing row alone could be an unloaded path, a clipped region or a frustum rejection.
     * In a straight column every ray to the target must cross the intermediate sections
     * from one face to the opposite face. Require a selected, solid, closed crossing. */
    public boolean blocked(SectionStore store, Section target, FrameInput f) {
        if (target.visit == epoch || !smart || !f.smartCulling() || radius != f.radius() || !sameView(f)) return false;
        Face step = corridor(f,target.x,target.y,target.z);
        if (step == null) return false;
        Section s = store.find(cx,cy,cz);
        if (s == null) return false;
        while ((s = s.adjacent(step)) != null && s != target) {
            if (s.row < 0 || !s.alive || !s.compiled || s.dirty || s.awaitingColumns != 0) return false;
            if ((open(s.connectivity,step.oppositeBit()) & step.bit) == 0)
                return layer(Layer.SOLID).get(s.row);
        }
        return false;
    }

    static Face corridor(FrameInput f, int x, int y, int z) {
        // Reject displaced or non-perspective eyes, including incompatible projection hooks.
        var p = f.projection();
        var v = f.view();
        if (p.m23() != -1 || p.m33() != 0 || p.m30() != 0 || p.m31() != 0
                || v.m30() != 0 || v.m31() != 0 || v.m32() != 0 || v.m33() != 1) return null;
        int dx = x - f.sectionX(), dy = y - f.sectionY(), dz = z - f.sectionZ();
        if (Math.abs(dx) > 1 && inside(f.y(),y) && inside(f.z(),z)) return dx > 0 ? Face.EAST : Face.WEST;
        if (Math.abs(dy) > 1 && inside(f.x(),x) && inside(f.z(),z)) return dy > 0 ? Face.UP : Face.DOWN;
        if (Math.abs(dz) > 1 && inside(f.x(),x) && inside(f.y(),y)) return dz > 0 ? Face.SOUTH : Face.NORTH;
        return null;
    }

    private static boolean inside(double position, int section) {
        double local = position - section * 16.0;
        return local > .01 && local < 15.99;
    }

    private boolean sameView(FrameInput f) {
        return x == f.x() && y == f.y() && z == f.z()
                && view.equals(f.view()) && projection.equals(f.projection());
    }

    /** Prepare only reachability and frustum bits. Sky callbacks still see the published rows.
     * Keep the earliest changed prefix across camera edits, new meshes and interrupted views. */
    public void prepare(SectionStore store, FrameInput f, Frustum frustum) {
        boolean sameView = sameView(f);
        boolean moved = cx != f.sectionX() || cy != f.sectionY()
                || cz != f.sectionZ() || radius != f.radius() || smart != f.smartCulling()
                || smart && !lines.sameRegion(f);
        boolean reveal = !moved && !sameView && !bounds.covers(f,frustum);
        if (!moved && !reveal && changes != -1 && changes != store.changes() && store.restartDepth(changes) == Integer.MAX_VALUE) {
            // The store advanced, but no reachable exit or column changed. Retain all rows.
            counts.retainedRows += reached;
            store.traversed(cy, this);
            changes = store.changes();
        }
        boolean recompute = moved || reveal || changes != store.changes();
        int retained = 0;
        if (!sameView || frustumStamp == 0) frustumStamp = store.nextFrustumStamp();
        if (recompute) {
            // Smart culling from an existing eye cell follows only monotone paths.
            // Any change to sample positions, root, or traversal mode requires a fresh flood.
            int restart = !reveal && changes != -1 && smart && f.smartCulling() && lines.at(f)
                    ? store.restartDepth(changes) : 0;
            cx = f.sectionX(); cy = f.sectionY(); cz = f.sectionZ();
            smart = f.smartCulling();
            radius = f.radius();
            Section eye = store.find(cx,cy,cz);
            // On a turn that reveals a skipped region, restore the full circle once.
            // Only narrow it again on a new camera region, never as the user turns.
            if (moved || reveal || eye == null) bounds.reset(f,frustum,moved && smart && eye != null);
            retained = traverse(store,f,restart,frustum,sameView,eye);
            store.traversed(cy, this);
            changes = store.changes();
            counts.traversals++;
        } else if (sameView) return;
        x=f.x(); y=f.y(); z=f.z();
        view.set(f.view()); projection.set(f.projection());
        int unchanged = recompute ? (sameView ? retained : 0) : select(frustum);
        if (unchanged != Integer.MAX_VALUE) {
            pendingFrom = Math.min(pendingFrom, unchanged);
            pendingLayers |= changedLayers;
        }
    }

    public boolean update(SectionStore store, FrameInput f, Frustum frustum) {
        prepare(store, f, frustum);
        int unchanged = pendingFrom;
        if (unchanged == Integer.MAX_VALUE) return false;
        int affectedLayers = pendingLayers;
        pendingFrom = Integer.MAX_VALUE;
        pendingLayers = 0;

        // The retained traversal prefix has identical identities and selection bits. Its last
        // selected cell tells us exactly where its rows end, without recounting any earlier bit.
        int last = selected.previousSetBit(unchanged-1);
        int kept = last < 0 ? 0 : reachable[last].row + 1;
        int old = visible.size();
        int bit = selected.nextSetBit(unchanged);
        while (bit >= 0 && kept < old && visible.get(kept) == reachable[bit]) {
            kept++;
            bit = selected.nextSetBit(bit+1);
        }
        if (bit < 0 && kept == old) return false;
        changedFrom = Math.min(changedFrom, kept);
        // A step can reorder thousands of rows without changing their membership. Only
        // invalidate departing cells. Survivors receive their new index directly below.
        for (int i = kept; i < old; i++) {
            var previous = visible.get(i);
            if (previous.visit != epoch || !previous.inFrustum) {
                if (layer(Layer.TRANSLUCENT).get(i)) water.set(previous,false);
                previous.select(-1);
            }
        }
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
            Section section = reachable[bit];
            int row=visible.size();
            boolean entering=section.row<0 || old==0;
            section.select(row);
            visible.add(section);
            if (section.dirty) dirty.set(row);
            if (section.local.length!=0) localEntities.set(row);
            if (section.mesh==null) continue;
            rendered.set(row);
            // All suffix bits were cleared above. Move only populated layers.
            // Existing water identities already have a place in the pending sweep.
            int mask=section.layerMask();
            for (int bits=mask;bits!=0;bits&=bits-1) layers[Integer.numberOfTrailingZeros(bits)].set(row);
            if (entering) {
                if ((mask & 1<<Layer.TRANSLUCENT.ordinal())!=0) water.set(section,true);
                if (section.readyAt!=0) firstDraw.add(section);
            }
        }
        for (int i = 0; i < layers.length; i++) {
            if (layers[i].length() > kept || (affected & 1 << i) != 0)
                revisions[i].reordered((affectedLayers & 1 << i) != 0);
        }
        counts.visibleUpdates++;
        return true;
    }

    private void test(Frustum frustum, Section s, int index) {
        // A resumed traversal can revisit the same cells under an unchanged projection.
        if (s.frustumStamp != frustumStamp) {
            s.inFrustum = frustum.section(s.x,s.y,s.z);
            s.frustumStamp = frustumStamp;
        }
        if (s.inFrustum) selected.set(index);
    }

    /** First changed position in the traversal, which includes cells outside the frustum.
     * update() converts this prefix to visible rows only after the last camera edit. */
    private int select(Frustum frustum) {
        int first = Integer.MAX_VALUE;
        changedLayers = 0;
        if (!anchored || !window.covers(frustum)) {
            anchored = true;
            window.anchor(frustum);
            edgeCount = 0;
            for (int i = 0; i < reached; i++) {
                var s = reachable[i];
                if (selectOne(frustum, i, s)) first = Math.min(first,i);
                if (window.nearEdge(s.x,s.y,s.z)) {
                    if (edgeCount == edge.length) edge = Arrays.copyOf(edge, edge.length * 2);
                    edge[edgeCount++] = i;
                }
            }
        } else {
            for (int j = 0; j < edgeCount; j++) {
                int i = edge[j];
                if (selectOne(frustum, i, reachable[i])) first = Math.min(first,i);
            }
        }
        return first;
    }

    private boolean selectOne(Frustum frustum, int row, Section s) {
        boolean inside = frustum.section(s.x, s.y, s.z);
        s.frustumStamp = frustumStamp;
        if (inside == s.inFrustum) return false;
        s.inFrustum = inside;
        selected.set(row, inside);
        changedLayers |= s.layerMask();
        return true;
    }

    private int firstAtDepth(int depth) {
        int lo = 0, hi = reached;
        while (lo < hi) {
            int mid = (lo+hi) >>> 1;
            Section s = reachable[mid];
            int d = Math.abs(s.x-cx)+Math.abs(s.y-cy)+Math.abs(s.z-cz);
            if (d < depth) lo = mid+1;
            else hi = mid;
        }
        return lo;
    }

    /** A changed exit at depth D cannot affect entrances at depth D or earlier.
     * Replay that frontier, preserving its exact order, then discover all later rows anew. */
    private int traverse(SectionStore store, FrameInput f, int restart, Frustum frustum, boolean sameView, Section eye) {
        int start = 0, retained = 0;
        boolean resume = restart > 0 && eye != null && reached > 0 && reachable[0] == eye;
        int stamp = epoch;
        if (resume) {
            start = firstAtDepth(restart);
            retained = start == reached ? start : firstAtDepth(restart+1);
        }
        if (resume && retained > reached/2) {
            // Same camera, root, depth ordering and sample locations. Clear the shorter
            // suffix in both visit tables, including cells removed from the column store.
            for (int i = retained; i < reached; i++) {
                Section s = reachable[i];
                s.visit = stamp-1;
                lines.forget(s);
            }
        } else {
            if (smart) lines.begin(f);
            stamp = ++epoch;
            for (int i = 0; i < retained; i++) {
                Section s = reachable[i];
                s.visit = stamp;
                lines.visit(s);
            }
        }
        int previous = reached;
        if (store.size() > reachable.length) {
            reachable = Arrays.copyOf(reachable, Math.max(store.size(), reachable.length + (reachable.length >> 1)));
        }
        reached = retained;
        if (resume) {
            counts.resumedTraversals++;
            counts.retainedRows += start;
        } else if (eye != null) {
            discover(eye,stamp,63,0);
        } else {
            int y = Math.clamp(cy, f.minSection(), f.maxSection()-1);
            for (int z = cz-radius; z <= cz+radius; z++) {
                for (int x = cx-radius; x <= cx+radius; x++) {
                    if (!bounds.within(x-cx,z-cz)) continue;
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
            Arrays.sort(reachable, 0, reached, Comparator.comparingDouble(s -> s.distance(f.x(),f.y(),f.z())));
        }
        anchored = false;
        changedLayers = -1;
        int unchanged = sameView ? retained : 0;
        if (unchanged < selected.length()) selected.clear(unchanged,selected.length());
        // A new projection invalidates even the BFS prefix. Only expand the suffix.
        for (int i=unchanged; i<start; i++) test(frustum,reachable[i],i);
        expand(eye,stamp,start,frustum,unchanged);
        if (previous > reached) Arrays.fill(reachable, reached, previous, null);
        counts.expandedRows += reached - start;
        return retained;
    }

    private void expand(Section eye, int stamp, int start, Frustum frustum, int unchanged) {
        for (int i=start; i<reached; i++) {
            Section from = reachable[i];
            if (i>=unchanged) test(frustum,from,i);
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
                enter(from.adjacent(Face.DOWN),stamp,Face.UP.bit,blocked);
            if ((available & Face.UP.bit)!=0 && (eye==null || y<cy+radius))
                enter(from.adjacent(Face.UP),stamp,Face.DOWN.bit,blocked);
            available &= bounds.horizontal(x-cx,z-cz);
            if ((available & Face.NORTH.bit)!=0) enter(from.adjacent(Face.NORTH),stamp,Face.SOUTH.bit,blocked);
            if ((available & Face.SOUTH.bit)!=0) enter(from.adjacent(Face.SOUTH),stamp,Face.NORTH.bit,blocked);
            if ((available & Face.WEST.bit)!=0) enter(from.adjacent(Face.WEST),stamp,Face.EAST.bit,blocked);
            if ((available & Face.EAST.bit)!=0) enter(from.adjacent(Face.EAST),stamp,Face.WEST.bit,blocked);
        }
    }

    private void enter(Section to, int stamp, int entry, int blocked) {
        if (to == null) return;
        if (to.visit != stamp) discover(to,stamp,entry,blocked|entry);
        else to.entrances |= entry;
    }

    private void discover(Section s, int stamp, int entries, int blocked) {
        if (smart) lines.visit(s);
        s.visit = stamp;
        s.entrances = entries;
        s.blockedDirections = blocked;
        reachable[reached++] = s;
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

    @Override public boolean exitsChanged(Section s, long nextMask) {
        // A newly reachable cell, or an extra entrance, already requires replaying
        // an earlier depth. That replay reads the latest mask even for skipped edits.
        if (!smart || s.visit != epoch || s.x == cx && s.y == cy && s.z == cz) return false;
        int changed = open(s.connectivity, s.entrances) ^ open(nextMask, s.entrances);
        return (changed & ~s.blockedDirections) != 0;
    }

    @Override public void published(Section s) {
        dirty.clear(s.row);
        localEntities.set(s.row,s.local.length > 0);
        if (s.mesh==null && !rendered.get(s.row)) return;
        boolean hadWater = layer(Layer.TRANSLUCENT).get(s.row);
        rendered.set(s.row,s.mesh != null);
        for (int layer = 0; layer < layers.length; layer++) {
            boolean present = (s.layerMask() & 1<<layer)!=0;
            revisions[layer].replace(s.row,layers[layer].get(s.row),present);
            layers[layer].set(s.row, present);
        }
        boolean hasWater = layer(Layer.TRANSLUCENT).get(s.row);
        if (hasWater) water.published(s);
        else if (hadWater) water.set(s,false);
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
