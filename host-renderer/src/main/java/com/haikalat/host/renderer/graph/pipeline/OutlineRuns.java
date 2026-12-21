package com.haikalat.host.renderer.graph.pipeline;

import com.haikalat.host.renderer.api.interop.Target;
import com.haikalat.host.renderer.api.interop.Target.Slot;
import com.haikalat.host.renderer.api.interop.Targets;
import com.haikalat.host.renderer.resource.material.Style;

import java.util.Arrays;

/** Stable order within each attachment. Only borrowed between binding and submitting a shared batch. */
public final class OutlineRuns {
    private int[] blocks = new int[16];
    private int size;
    private Target main, mask;

    public int size() { return size; }
    public int block(int i) { return blocks[i]; }

    public boolean defer(int block, Style style, int texture, Targets targets) {
        if (style != Style.OUTLINE) return false;
        if (size == 0) {
            Target a = targets.require(Slot.MAIN), b = targets.require(Slot.OUTLINE);
            // A render target may be borrowed, aliased or rebound by another renderer.
            if (a.framebuffer() == b.framebuffer() || samples(a,b.color()) || samples(a,b.depth())) return false;
            if (samples(a,texture) || samples(b,texture)) return false;
            main = a;
            mask = b;
        } else if (samples(main,texture) || samples(mask,texture)) return false;
        if (size == blocks.length) blocks = Arrays.copyOf(blocks,size*2);
        blocks[size++] = block;
        return true;
    }

    /** Only opaque world materials may pass a pending mask. Other targets and style changes form a boundary. */
    public boolean independent(Slot slot, Style style, int texture, int light) {
        if (slot != Slot.MAIN || style != Style.MODEL && style != Style.OFFSET_MODEL
                && style != Style.SOLID && style != Style.DECAL) return false;
        return !samples(mask,texture) && (!style.light || !samples(mask,light));
    }

    private static boolean samples(Target t, int texture) {
        return texture > 0 && (texture == t.color() || texture == t.depth());
    }

    public void clear() {
        size = 0;
        main = mask = null;
    }
}
