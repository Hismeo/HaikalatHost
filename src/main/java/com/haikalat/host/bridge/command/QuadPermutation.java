package com.haikalat.host.bridge.command;

import it.unimi.dsi.fastutil.ints.IntArrays;
import it.unimi.dsi.fastutil.ints.IntComparator;

import java.util.Arrays;

/** A stable, far-to-near permutation. The output length is the live prefix of the key array. */
final class QuadPermutation {
    private final IntComparator farFirst = (a, b) -> compare(a, b);
    private float[] distances;
    private int[] work = new int[0], keys = new int[0], histogram;

    void sort(float[] input, int[] order) {
        if (order.length < 256) {
            merge(input, order);
            return;
        }
        int n = order.length;
        if (work.length < n) work = new int[input.length];
        if (keys.length < n) keys = new int[input.length];
        if (histogram == null) histogram = new int[256];
        int previous = 0, changed = 0;
        boolean sorted = true;
        for (int i = 0; i < n; i++) {
            // Unsigned ascending bytes in reverse Float.compare order. Canonicalize all
            // NaNs, keep -0 below +0, and never reverse the relative order of equal keys.
            int bits = Float.floatToIntBits(input[i]);
            int key = bits < 0 ? bits : bits ^ Integer.MAX_VALUE;
            keys[i] = key;
            order[i] = i;
            sorted &= Integer.compareUnsigned(previous, key) <= 0;
            if (i != 0) changed |= key ^ previous;
            previous = key;
        }
        if (sorted) return;

        int[] src = order, dest = work;
        for (int shift = 0; shift < Integer.SIZE; shift += Byte.SIZE) {
            if ((changed >>> shift & 255) == 0) continue;
            Arrays.fill(histogram, 0);
            for (int i = 0; i < n; i++) histogram[keys[i] >>> shift & 255]++;
            int next = 0;
            for (int i = 0; i < histogram.length; i++) {
                int size = histogram[i];
                histogram[i] = next;
                next += size;
            }
            for (int i = 0; i < n; i++) {
                int quad = src[i];
                dest[histogram[keys[quad] >>> shift & 255]++] = quad;
            }
            int[] swap = src;
            src = dest;
            dest = swap;
        }
        if (src != order) System.arraycopy(src, 0, order, 0, n);
    }

    void merge(float[] input, int[] order) {
        if (work.length < order.length) work = new int[input.length];
        distances = input;
        // fastutil 8.5.12 alternates source/destination and expects a populated support array.
        for (int i = 0; i < order.length; i++) order[i] = work[i] = i;
        IntArrays.mergeSort(order, 0, order.length, farFirst, work);
        distances = null;
    }

    private int compare(int a, int b) { return Float.compare(distances[b], distances[a]); }
}
