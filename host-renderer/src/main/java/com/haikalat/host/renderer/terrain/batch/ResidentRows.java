package com.haikalat.host.renderer.terrain.batch;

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
