package com.haikalat.host.renderer.terrain.visibility;

import com.haikalat.host.renderer.api.input.FrameInput;
import com.haikalat.host.renderer.terrain.section.Section;
import it.unimi.dsi.fastutil.objects.ObjectLinkedOpenHashSet;
import java.util.BitSet;
import java.util.List;

/** Retain the turn of each visible section across row shifts and camera steps.
 * Only the order of CPU checks changes. Draws still use the visible traversal. */
public final class TranslucentRows {
    static final int MAX_ROWS = 24, MAX_INDICES = (1<<20)/Integer.BYTES;
    private static final int NEAR_ROWS = 8;
    private final ObjectLinkedOpenHashSet<Section> order = new ObjectLinkedOpenHashSet<>();
    // A row that was hidden during a move may still have indices for an older eye.
    // Keep its identity while other rows move, without restarting the full sweep.
    private final ObjectLinkedOpenHashSet<Section> entered = new ObjectLinkedOpenHashSet<>();
    private final List<Section> visible;
    private final BitSet layer;
    private int pending, visited, indices, near;
    private Section first;
    private double eyeX = Double.POSITIVE_INFINITY, eyeY, eyeZ;

    TranslucentRows(List<Section> visible, BitSet layer) {
        this.visible = visible;
        this.layer = layer;
    }

    void set(Section s, boolean present) {
        if (present) {
            if (order.add(s)) entered.add(s);
        } else if (order.remove(s)) {
            entered.remove(s);
            pending = Math.min(pending, order.size()-entered.size());
        }
    }

    // A freshly installed mesh already owns indices for the current eye.
    void published(Section s) {
        order.add(s);
        entered.remove(s);
    }

    public void begin(FrameInput frame) {
        double dx=frame.x()-eyeX, dy=frame.y()-eyeY, dz=frame.z()-eyeZ;
        // Reordering does not change distances. Accumulate motion just as for a straight
        // walk. The entered set handles rows that missed earlier camera steps.
        boolean refresh = dx*dx+dy*dy+dz*dz > 1;
        if (refresh) {
            eyeX=frame.x(); eyeY=frame.y(); eyeZ=frame.z();
        }
        begin(refresh);
    }

    public void begin(boolean refresh) {
        if (refresh) {
            pending = order.size();
            entered.clear();
        }
        first = null;
        visited = indices = 0;
        near = refresh && pending>MAX_ROWS ? layer.nextSetBit(0) : -1;
    }

    public boolean drained() { return pending==0 && entered.isEmpty(); }

    public Section next() {
        if (visited==MAX_ROWS) return null;
        if (pending==0) return entered.isEmpty() ? null : entered.first();
        // Always serve the oldest entry first. Even an oversized section gets a turn.
        if (visited==0) {
            first=order.first();
            return first;
        }
        while (near>=0 && visited<=NEAR_ROWS) {
            Section s = visible.get(near);
            near = layer.nextSetBit(near+1);
            if (s!=first) return s;
        }
        return order.first();
    }

    /** Reserve before writing. If the write fails, retry that identity first next frame. */
    public boolean reserve(Section s, int count) {
        if (indices!=0 && count>MAX_INDICES-indices) return false;
        if (s!=order.first()) order.addAndMoveToFirst(s);
        indices+=count;
        return true;
    }

    public void complete(Section s) {
        order.addAndMoveToLast(s);
        entered.remove(s);
        visited++;
        if (pending>0) pending--;
    }
}
