package com.haikalat.host.renderer.terrain.batch;

import java.util.Arrays;
import java.util.BitSet;

/**
 * A mesh generation is unique within its terrain arena. The same allocation may need
 * sequential uint indices in one group and generated ushort indices in a different group.
 * Store the index layout with the generation. No references to retired meshes survive.
 */
final class ResidentRows {
    private long[] keys = new long[0];
    private final BitSet dirty=new BitSet();
    private int committed, previous, first, end, changed;

    int capacity() { return keys.length; }
    int plan(TableRanges ranges) { return ranges.remap(dirty,first,end,changed); }

    void begin(int size, boolean sameOrigin) {
        boolean grow = size > keys.length;
        previous = sameOrigin && !grow ? committed : 0;
        // A partial write or failed GPU transfer invalidates the table until commit.
        committed = 0;
        if (grow) keys = new long[Math.max(16, Integer.highestOneBit(size-1) << 1)];
        first = end = changed = 0;
        dirty.clear();
    }

    /** Separate MDI calls need not be adjacent. A shrinking page can leave a small gap
     * without pushing every later page down. Never grow the buffers to retain a start. */
    int pageStart(int next, int oldStart, int spare) {
        int gap = oldStart - next;
        if (gap <= 0 || gap > Math.min(16,spare) || oldStart > previous) return next;
        // Skipped commands are neither drawn nor refreshed when the eye cell changes.
        // Force a fresh write on reuse, even if exactly the same mesh comes back.
        Arrays.fill(keys,next,oldStart,0L);
        return oldStart;
    }

    /** A page that lost or gained a prefix can keep its old end. Probe the first
     * overlapping row before spending space on that placement. map still verifies
     * every generation, including the index format, before skipping a write. */
    int align(int next, int start, int spare, int shift, long generation, boolean narrow) {
        int candidate=start+shift;
        int overlap=Math.max(start,candidate);
        if (candidate>=next && candidate-next<=Math.min(16,spare) && overlap<previous
                && keys[overlap]==(narrow ? ~generation : generation)) start=candidate;
        return pageStart(next,start,spare);
    }

    boolean map(int row, long generation, boolean narrow) {
        long key = narrow ? ~generation : generation;
        if (row < previous && keys[row] == key) return false;
        keys[row] = key;
        if (previous>0) dirty.set(row);
        changed++;
        if (end == 0) {
            first = row;
            end = row + 1;
        } else {
            first = Math.min(first,row);
            end = Math.max(end,row+1);
        }
        return true;
    }

    void replaced(int row, long generation, boolean narrow) {
        keys[row] = narrow ? ~generation : generation;
    }

    void commit(int size) { committed = size; }

    void invalidate() { committed = 0; }
}
