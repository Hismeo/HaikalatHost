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

    // Compare only cells actually rebuilt. Equal per-cell lengths also preserve the
    // position of every transparent quad relative to the unchanged interior.
    boolean matches(int at, int[][] words, int[] start, int[] end) {
        for (int i=0; i<layers.length; i++) {
            int p = at + 2 + 2*i;
            if (!Arrays.equals(layers[i],spans[p],spans[p+1],words[i],start[i],end[i])) return false;
        }
        return true;
    }

    void record(int cell, int dependencies, int[] start, int[] end) {
        if ((missing & dependencies) != 0) append(cell,dependencies,start,end,0);
    }

    // Resolved cells remain in the border allocation until the next full rebuild.
    void append(int cell, int dependencies, int[] start, int[] end, int waterBefore) {
        if (size == spans.length) spans = Arrays.copyOf(spans,size * 2);
        spans[size++] = cell;
        spans[size++] = dependencies & missing;
        for (int i = 0; i < Layer.COUNT; i++) {
            spans[size++] = start[i];
            spans[size++] = end[i];
        }
        spans[size++] = waterBefore;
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

    int[] seal(int[][] words, int[] used, long connectivity, long[] local, long[] global) {
        this.connectivity = connectivity;
        this.local = local;
        this.global = global;
        int[] scratch = spans;
        spans = size == 0 ? SectionMesh.NO_VERTICES : Arrays.copyOf(scratch,size);
        for (int i = 0; i < Layer.COUNT; i++)
            if (layers[i]==null) layers[i] = used[i] == 0 ? SectionMesh.NO_VERTICES : Arrays.copyOf(words[i],used[i]);
        return scratch;
    }
}
