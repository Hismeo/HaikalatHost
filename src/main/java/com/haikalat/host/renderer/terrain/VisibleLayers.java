package com.haikalat.host.renderer.terrain;

import java.util.Arrays;
import java.util.ListIterator;
import java.util.function.Function;
import java.util.function.ToIntBiFunction;

/**
 * One stock visible order for all four terrain passes and Tripwire. The publication
 * proof is checked again at every layer boundary, including after external callbacks.
 * Only rows that changed can invalidate a layer's ordered draw sequence.
 */
final class VisibleLayers<S, M> {
    static final int TRIPWIRE = 4;
    private final Object[] sections, meshes;
    private final byte[] masks;
    private final LayerRows[] rows = new LayerRows[TRIPWIRE + 1];
    private final LayerRows.Scan cursor = new LayerRows.Scan();
    private final long[] versions = new long[rows.length];
    private final Function<S, M> current;
    private final ToIntBiFunction<S, M> classify;
    private int size;

    VisibleLayers(int capacity, Function<S, M> current, ToIntBiFunction<S, M> classify) {
        this.current = current;
        this.classify = classify;
        sections = new Object[capacity];
        meshes = new Object[capacity];
        masks = new byte[capacity];
        for (int i = 0; i < rows.length; i++) rows[i] = new LayerRows(capacity);
    }

    /** An unknown section, mesh or iterator extent must leave the original cursor untouched. */
    boolean capture(ListIterator<S> it, boolean reverse) {
        int start = it.nextIndex();
        if (reverse ? it.hasNext() || start > sections.length : start != 0) return false;
        try {
            return capture(it, reverse, start);
        } catch (RuntimeException failure) {
            clear();
            ResidentRun.rewind(it, start);
            throw failure;
        }
    }

    private boolean capture(ListIterator<S> it, boolean reverse, int start) {
        int at = start;
        while (reverse ? it.hasPrevious() : it.hasNext()) {
            S section = reverse ? it.previous() : it.next();
            int row = reverse ? --at : at++;
            if (row == sections.length) return reject(it, start);
            M mesh = current.apply(section);
            if (mesh == null) return reject(it, start);
            if (section == sections[row] && mesh == meshes[row]) continue;
            int mask = classify.applyAsInt(section, mesh);
            if (mask < 0 || mask >= (1 << rows.length)) return reject(it, start);
            sections[row] = section;
            meshes[row] = mesh;
            change(row, mask);
        }
        int n = reverse ? start : at;
        if (size > n) {
            for (int i = n; i < size; i++) change(i, 0);
            Arrays.fill(sections, n, size, null);
            Arrays.fill(meshes, n, size, null);
        }
        size = n;
        return true;
    }

    private void change(int row, int mask) {
        int before = masks[row];
        masks[row] = (byte) mask;
        // Even a replacement with the same occupancy can have different geometry.
        for (int bits = before | mask; bits != 0; bits &= bits - 1) {
            int layer = Integer.numberOfTrailingZeros(bits);
            versions[layer]++;
            if (((before ^ mask) & (1 << layer)) != 0) rows[layer].flip(row);
        }
    }

    private boolean reject(ListIterator<S> it, int start) {
        ResidentRun.rewind(it, start);
        clear();
        return false;
    }

    void clear() {
        Arrays.fill(sections, null);
        Arrays.fill(meshes, null);
        Arrays.fill(masks, (byte) 0);
        for (int i = 0; i < rows.length; i++) {
            rows[i].clear();
            versions[i]++;
        }
        size = 0;
    }

    int size() { return size; }
    long version(int layer) { return versions[layer]; }
    boolean empty(int layer) { return rows[layer].isEmpty(); }

    /** A view has one active selection at a time. Do not retain across a submit or callback. */
    LayerRows.Scan scan(int layer, boolean reverse) {
        cursor.start(rows[layer], size, reverse);
        return cursor;
    }

    /**
     * capture() consumed the complete list. Resume just past a buffered external draw
     * or the last encoded command. Trailing empty rows alone need no second scan.
     */
    void resume(ListIterator<S> original, int row, boolean buffered, boolean full) {
        if (buffered || full && cursor.next() >= 0) {
            ResidentRun.rewind(original, row);
        }
    }

    @SuppressWarnings("unchecked")
    S section(int row) { return (S) sections[row]; }

    @SuppressWarnings("unchecked")
    M mesh(int row) { return (M) meshes[row]; }
}
