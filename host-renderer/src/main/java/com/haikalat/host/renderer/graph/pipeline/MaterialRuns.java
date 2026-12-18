package com.haikalat.host.renderer.graph.pipeline;

import com.haikalat.host.renderer.resource.material.Style;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import java.util.Arrays;

/** Depth-writing materials are grouped in first-seen order. Shadows follow the
 * opaque bodies, while translucent, fixed-sheet and custom draws end the run. */
public final class MaterialRuns {
    private final Long2IntOpenHashMap heads = new Long2IntOpenHashMap();
    private int[] first = new int[32], tail = new int[32], next = new int[32];
    private int groups, shadow = -1, shadowTexture, shadowTail;

    public MaterialRuns() { heads.defaultReturnValue(-1); }

    public boolean add(int block, Style style, int texture, int overlay) {
        if (overlay < -1 || overlay > 255 || style == Style.DECAL && overlay != 0) return false;
        boolean decal = style == Style.DECAL;
        if (decal && shadow >= 0 && shadowTexture != texture) return false;
        if (!decal && style != Style.SOLID && style != Style.MODEL && style != Style.OFFSET_MODEL) return false;
        if (block >= next.length) next = Arrays.copyOf(next, Math.max(next.length * 2, block + 1));
        next[block] = -1;
        if (decal) {
            if (shadow < 0) {
                shadow = block;
                shadowTexture = texture;
                shadowTail = block;
            } else {
                next[shadowTail] = block;
                shadowTail = block;
            }
            return true;
        }
        // Texture names use the full low word. The signed overlay and material each
        // occupy 16 bits so a hurt model cannot inherit another instance's uniform.
        long key = (long)overlay << 48 | (long)style.ordinal() << 32 | Integer.toUnsignedLong(texture);
        int group = heads.putIfAbsent(key, groups);
        if (group < 0) {
            if (groups == first.length) {
                first = Arrays.copyOf(first, groups * 2);
                tail = Arrays.copyOf(tail, groups * 2);
            }
            group = groups++;
            first[group] = block;
        } else {
            next[tail[group]] = block;
        }
        tail[group] = block;
        return true;
    }

    public int size() { return groups + (shadow >= 0 ? 1 : 0); }
    public int first(int group) { return group == groups ? shadow : first[group]; }
    public int next(int block) { return next[block]; }

    public void clear() {
        heads.clear();
        groups = 0;
        shadow = -1;
    }
}
