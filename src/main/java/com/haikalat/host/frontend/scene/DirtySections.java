package com.haikalat.host.frontend.scene;

import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Render-thread index of rows that still need a dirty check. A worker can cancel a
 * rebuild and dirty its section again, so the notification must cross threads.
 */
public final class DirtySections {
    // No references to worlds or dispatchers. A change in a second view only forces a rescan.
    private static final AtomicLong CHANGES = new AtomicLong();
    private Object[] order = new Object[0];
    private int[] rows = new int[0];
    private long observed;
    private int size = -1, count;

    public static void changed() { CHANGES.incrementAndGet(); }

    /**
     * Only identity matters. The backing array of ObjectArrayList may be reused, replaced,
     * or edited in place. Capture the generation BEFORE reading any dirty flags.
     */
    public int collect(Object[] visible, int length) {
        long start = CHANGES.get();
        if (size == length && observed == start && matches(visible)) {
            int kept = 0;
            for (int i = 0; i < count; i++) {
                int row = rows[i];
                if (((RenderSection) visible[row]).isDirty()) rows[kept++] = row;
            }
            return count = kept;
        }
        if (length > order.length) {
            int capacity = Math.max(length, order.length + (order.length >> 1));
            order = new Object[capacity];
            rows = new int[capacity];
        } else if (length < size) {
            Arrays.fill(order, length, size, null);
        }
        size = -1;
        count = 0;
        for (int i = 0; i < length; i++) {
            Object section = visible[i];
            if (section == null || section.getClass() != RenderSection.class) {
                Arrays.fill(order, null);
                return -1;
            }
            if (((RenderSection) section).isDirty()) rows[count++] = i;
        }
        System.arraycopy(visible, 0, order, 0, length);
        size = length;
        observed = start;
        return count;
    }

    private boolean matches(Object[] visible) {
        for (int i = 0; i < size; i++) if (visible[i] != order[i]) return false;
        return true;
    }

    public int row(int index) { return rows[index]; }

    public void clear() {
        if (size > 0) Arrays.fill(order, 0, size, null);
        size = -1;
    }
}
