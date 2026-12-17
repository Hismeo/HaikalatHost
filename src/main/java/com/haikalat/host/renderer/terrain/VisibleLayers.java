package com.haikalat.host.renderer.terrain;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;

import java.util.Arrays;
import java.util.List;
import java.util.ListIterator;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Predicate;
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
    private final Predicate<S> supported;
    private final Function<S, M> current;
    private final Function<S, AtomicReference<M>> publication;
    private final AtomicReference<M>[] cells;
    private final ToIntBiFunction<S, M> classify;
    private int size;

    /** Only a verified getter backed by a final AtomicReference may supply a publication cell. */
    @SuppressWarnings("unchecked")
    VisibleLayers(int capacity, Predicate<S> supported, Function<S, M> current,
                  Function<S, AtomicReference<M>> publication, ToIntBiFunction<S, M> classify) {
        this.supported = supported;
        this.current = current;
        this.publication = publication;
        cells = publication == null ? null : (AtomicReference<M>[]) new AtomicReference<?>[capacity];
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

    /** A world-owned layer may project the list by index without consuming or rewinding an iterator.
     * The list and even a previously empty section can change during an external stage callback. */
    boolean captureIndexed(List<S> list, boolean reverse) {
        int n = list.size();
        if (n > sections.length) return false;
        try {
            // Only the exact stock list exposes the same order as get(i). Never retain its array
            // across a callback, and keep the generic element type erased (often an Object[]).
            S[] entries = list.getClass() == ObjectArrayList.class ? ((ObjectArrayList<S>) list).elements() : null;
            for (int i = 0; i < n; i++) {
                int row = reverse ? n - 1 - i : i;
                if (!accept(row, entries == null ? list.get(row) : entries[row])) {
                    clear();
                    return false;
                }
            }
            finish(n);
            return true;
        } catch (RuntimeException failure) {
            clear();
            throw failure;
        }
    }

    private boolean capture(ListIterator<S> it, boolean reverse, int start) {
        int at = start;
        while (reverse ? it.hasPrevious() : it.hasNext()) {
            S section = reverse ? it.previous() : it.next();
            int row = reverse ? --at : at++;
            if (row == sections.length || !accept(row, section)) return reject(it, start);
        }
        finish(reverse ? start : at);
        return true;
    }

    private boolean accept(int row, S section) {
        if (section == null) return false;
        boolean same = section == sections[row];
        if (!same) {
            if (!supported.test(section)) return false;
            if (cells != null) cells[row] = publication.apply(section);
        }
        // Keep the cell, never its value. A worker or event can replace even an EMPTY mesh
        // between adjacent layers without changing the list or going through setCompiled().
        M mesh = cells == null ? current.apply(section) : cells[row].get();
        if (same && mesh == meshes[row]) return true;
        return replace(row, section, mesh);
    }

    private boolean replace(int row, S section, M mesh) {
        if (mesh == null) return false;
        int mask = classify.applyAsInt(section, mesh);
        if (mask < 0 || mask >= (1 << rows.length)) return false;
        sections[row] = section;
        meshes[row] = mesh;
        change(row, mask);
        return true;
    }

    private void finish(int n) {
        if (size > n) {
            for (int i = n; i < size; i++) change(i, 0);
            Arrays.fill(sections, n, size, null);
            Arrays.fill(meshes, n, size, null);
            if (cells != null) Arrays.fill(cells, n, size, null);
        }
        size = n;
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
        if (cells != null) Arrays.fill(cells, null);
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
    boolean hasRemainder(boolean buffered, boolean full) {
        return buffered || full && cursor.next() >= 0;
    }

    @SuppressWarnings("unchecked")
    S section(int row) { return (S) sections[row]; }

    @SuppressWarnings("unchecked")
    M mesh(int row) { return (M) meshes[row]; }
}
