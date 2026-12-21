package com.haikalat.host.renderer.terrain.mesh;

import com.haikalat.host.renderer.api.asset.Layer;
import java.util.Arrays;

/**
 * Only an incomplete section retains raw geometry. Each entry marks the vertex ranges
 * of one cell affected by absent columns, including cells that emitted zero vertices.
 * A range can change length without changing the order of neighboring quads.
 * Owned by one worker until publication. Never references a game snapshot or a pool array.
 */
public final class BorderMesh {
    static final int STRIDE = 3 + 2 * Layer.COUNT;
    static final int WATER = Layer.TRANSLUCENT.ordinal();
    static final int QUAD = 4 * SectionMesh.WORDS;
    public final int missing;
    int[] spans;
    int size;
    final int[][] layers = new int[Layer.COUNT][];
    long[] local, global;
    long connectivity;
    boolean hasExtras;

    public BorderMesh(int missing) {
        this.missing = missing;
    }

    // A repair keeps every cell (including resolved and empty ones) in traversal order.
    // Only dependency masks and offsets in layers with different output need updating.
    void inherit(BorderMesh previous) {
        spans = previous.spans.clone();
        size = previous.size;
        connectivity = previous.connectivity;
        local = previous.local;
        global = previous.global;
    }

    void record(int cell, int dependencies, int[] start, int[] end) {
        if ((missing & dependencies) == 0) return;
        if (size == spans.length) spans = Arrays.copyOf(spans,size * 2);
        spans[size++] = cell;
        spans[size++] = dependencies & missing;
        for (int i = 0; i < Layer.COUNT; i++) {
            spans[size++] = start[i];
            spans[size++] = end[i];
        }
        spans[size++] = 0;
    }

    /** Each edit row holds the changed layer bits followed by the cumulative end
     * of each replacement in scratch. Copy whole runs between those replacements. */
    int[] merge(int layer,int[] edits,int[] scratch,int length,BorderMesh next,int firstEdit,int lastEdit) {
        int[] original = layers[layer];
        // When a large suffix survives intact, initialize the allocation with one
        // aligned bulk copy. At most a quarter of its words will be overwritten.
        int skip=original.length-length;
        int tail=original.length-spans[lastEdit+3+2*layer];
        boolean seeded=skip>=0 && tail>=length-(length>>>2);
        int[] merged = length==0 ? SectionMesh.NO_VERTICES
                : seeded ? Arrays.copyOfRange(original,skip,original.length) : new int[length];
        int old=0, fresh=0, out=0;
        // Only a retained border needs offsets for cells between edits.
        for (int at=firstEdit; at<size; at=next!=null ? at+STRIDE
                : at==lastEdit ? size : edits[at+1+Layer.COUNT+layer]) {
            int p=at+2+2*layer;
            int first=spans[p], end=spans[p+1];
            if (next!=null) next.spans[p]=first+(out-old);
            if ((edits[at] & (1<<layer))!=0) {
                int stable=first-old;
                if (stable>0) System.arraycopy(original,old,merged,out,stable);
                out+=stable;
                int count=edits[at+1+layer]-fresh;
                if (count>0) System.arraycopy(scratch,fresh,merged,out,count);
                out+=count;
                fresh+=count;
                old=end;
            }
            if (next!=null) next.spans[p+1]=end+(out-old);
        }
        if (!seeded && old<original.length) System.arraycopy(original,old,merged,out,original.length-old);
        return merged;
    }

    /** Partition once, before compact encoding. Compact position tails are relative to
     * their own allocation. Rewrite the cell ranges to address just the border cache. */
    void separate(int[][] words, int[] used) {
        for (int layer=0; layer<Layer.COUNT; layer++) {
            // A cutout's top and side can cover the same depth sample. Drawing the
            // interior first changes which face wins. Keep cutouts and tripwire in
            // cell order. Water has its own ordered indices across both allocations.
            if (size != 0 && layer != Layer.SOLID.ordinal() && layer != WATER) {
                layers[layer] = used[layer] == 0 ? SectionMesh.NO_VERTICES : Arrays.copyOf(words[layer],used[layer]);
                used[layer] = 0;
                continue;
            }
            int offset=2+2*layer, length=0;
            for (int i=offset; i<size; i+=STRIDE) length += spans[i+1]-spans[i];
            int[] edge = layers[layer] = length==0 ? SectionMesh.NO_VERTICES : new int[length];
            int start=0, stable=0, border=0;
            for (int at=0; at<size; at+=STRIDE) {
                int i=at+offset, first=spans[i], end=spans[i+1];
                if (first>start && stable!=start)
                    System.arraycopy(words[layer],start,words[layer],stable,first-start);
                stable+=first-start;
                if (layer==WATER) spans[at+STRIDE-1]=stable/QUAD;
                if (end>first) System.arraycopy(words[layer],first,edge,border,end-first);
                spans[i]=border;
                border+=end-first;
                spans[i+1]=border;
                start=end;
            }
            if (used[layer]>start && start!=stable)
                System.arraycopy(words[layer],start,words[layer],stable,used[layer]-start);
            used[layer]-=length;
        }
    }

    int[] seal(long connectivity, long[] local, long[] global) {
        this.connectivity = connectivity;
        this.local = local;
        this.global = global;
        int[] scratch = spans;
        spans = size == 0 ? SectionMesh.NO_VERTICES : Arrays.copyOf(scratch,size);
        return scratch;
    }
}
