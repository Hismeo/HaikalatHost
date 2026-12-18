package com.haikalat.host.renderer.terrain.batch;

import java.util.BitSet;

/** A remap can cut the upload around resident islands. Keep a bounded number
 * of calls even if the new page order interleaves thousands of small edits. */
final class TableRanges {
    private static final int MAX=4;
    private static final int MIN_GAP=64;
    private final int[] starts=new int[MAX], ends=new int[MAX];
    private int size;

    int size() { return size; }
    int start(int index) { return starts[index]; }
    int end(int index) { return ends[index]; }

    void full(int rows) {
        size=0;
        if (rows>0) add(0,rows);
    }

    private void add(int from,int to) {
        if (size!=0 && from-ends[size-1]<MIN_GAP) {
            ends[size-1]=to;
            return;
        }
        if (size==MAX) {
            // Preserve the largest three resident islands, even if a long
            // unchanged middle follows several small edits near the front.
            int merge=1;
            for (int i=2;i<size;i++) if (gap(i)<gap(merge)) merge=i;
            if (from-ends[size-1]<=gap(merge)) {
                ends[size-1]=to;
                return;
            }
            ends[merge-1]=ends[merge];
            for (int i=merge;i+1<size;i++) {
                starts[i]=starts[i+1];
                ends[i]=ends[i+1];
            }
            size--;
        }
        starts[size]=from;
        ends[size++]=to;
    }

    private int gap(int at) { return starts[at]-ends[at-1]; }

    /** Small replacements keep their precise CPU upload. Coalesce only the compute work. */
    void edits(int[] sorted,int count) {
        size=0;
        for (int i=0;i<count;i++) add(sorted[i],sorted[i]+1);
    }

    int remap(BitSet dirty,int first,int end,int changed) {
        size=0;
        if (changed==0) return 0;
        if (end-first-changed<MIN_GAP) {
            add(first,end);
            return end-first;
        }
        for (int from=first;from<end;) {
            int to=Math.min(end,dirty.nextClearBit(from));
            add(from,to);
            if (to==end) break;
            from=dirty.nextSetBit(to);
            if (from<0) throw new IllegalStateException("Missing end of changed terrain range");
        }
        int uploaded=0;
        for (int i=0;i<size;i++) uploaded+=ends[i]-starts[i];
        return uploaded;
    }
}
