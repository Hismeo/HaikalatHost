package com.haikalat.host.renderer.terrain;

import com.haikalat.host.renderer.api.input.Cell;
import com.haikalat.host.renderer.api.input.SectionInput.Change;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import java.util.Arrays;

/** Ordered game notifications for a single world generation. No per-notification allocations. */
final class SectionChanges {
    interface Sink { void accept(Change kind, int x, int y, int z); }

    private Change[] kinds = new Change[256];
    private int[] positions = new int[3 * kinds.length];
    private final LongOpenHashSet unloaded = new LongOpenHashSet();
    private int count;
    private boolean invalidate;

    boolean pending() { return count != 0 || invalidate; }
    boolean removed(int x, int z) { return !unloaded.isEmpty() && unloaded.contains(Cell.column(x, z)); }

    void add(Change kind, int x, int y, int z) {
        if (kind == Change.VISIBILITY) {
            invalidate = true;
            return;
        }
        int p = count * 3;
        if (count != 0 && kinds[count - 1] == kind && positions[p - 3] == x
                && positions[p - 2] == y && positions[p - 1] == z) return;
        if (kind == Change.UNLOAD) unloaded.add(Cell.column(x, z));
        if (count == kinds.length) {
            kinds = Arrays.copyOf(kinds, Math.multiplyExact(count, 2));
            positions = Arrays.copyOf(positions, Math.multiplyExact(p, 2));
        }
        kinds[count++] = kind;
        positions[p] = x;
        positions[p + 1] = y;
        positions[p + 2] = z;
    }

    void drain(Sink sink) {
        for (int i = 0, p = 0; i < count; i++, p += 3)
            sink.accept(kinds[i], positions[p], positions[p + 1], positions[p + 2]);
        if (invalidate) sink.accept(Change.VISIBILITY, 0, 0, 0);
        count = 0;
        invalidate = false;
        unloaded.clear();
    }
}
