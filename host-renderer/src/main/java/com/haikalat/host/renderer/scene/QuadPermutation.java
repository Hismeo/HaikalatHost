package com.haikalat.host.renderer.scene;

import it.unimi.dsi.fastutil.ints.IntArrays;
import it.unimi.dsi.fastutil.ints.IntComparator;

import java.util.Arrays;

/** Stable far-to-near order shared by terrain, translucent models and world-space text. */
public final class QuadPermutation {
    private final IntComparator farFirst = this::compare;
    private float[] distances;
    private int[] work = new int[0], keys = new int[0], histogram;

    /**
     * Revalidate an exact-size scratch permutation against the current keys, including stable
     * ties. Strict order on (distance descending, original index ascending) also proves that
     * every index occurs exactly once. Neither camera identity nor a hash is sufficient.
     */
    public static boolean stillOrdered(float[] input, int[] order) {
        if (order.length == 0) return true;
        int first = order[0];
        if (first < 0 || first >= order.length) return false;
        long previous = ranked(input[first], first);
        for (int i = 1; i < order.length; i++) {
            int index = order[i];
            if (index < 0 || index >= order.length) return false;
            long current = ranked(input[index], index);
            if (current <= previous) return false;
            previous = current;
        }
        return true;
    }

    // Unsigned ascending bytes in reverse Float.compare order. Canonicalize NaNs and keep -0 below +0.
    private static int key(float value) {
        int bits = Float.floatToIntBits(value);
        return bits < 0 ? bits : bits ^ Integer.MAX_VALUE;
    }

    private static long ranked(float value, int index) {
        // Bias the unsigned key for one signed comparison, including the stable tie breaker.
        return (long) (key(value) ^ Integer.MIN_VALUE) << 32 | index;
    }

    private static boolean descending(float[] input, int n) {
        for (int i = 1; i < n; i++) {
            if (Float.compare(input[i - 1], input[i]) < 0) return false;
        }
        return true;
    }

    public void sort(float[] input, int[] order) {
        sort(input,order,order.length);
    }

    /** Sort the live prefix. A short text run can reuse the preceding line's workspace. */
    public void sort(float[] input, int[] order, int n) {
        if (n < 0 || n > input.length || n > order.length) throw new IllegalArgumentException("Invalid quad count");
        if (n < 256) {
            merge(input, order, n);
            return;
        }
        if (descending(input, n)) {
            for (int i = 0; i < n; i++) order[i] = i;
            return;
        }
        if (work.length < n) work = new int[input.length];
        if (keys.length < n) keys = new int[input.length];
        if (histogram == null) histogram = new int[4 * 256];
        else Arrays.fill(histogram, 0);
        int changed = 0;
        for (int i = 0; i < n; i++) {
            int key = key(input[i]);
            keys[i] = key;
            // Count all digits while the key is in a register. The first scatter uses
            // the input index directly, so no identity permutation has to be read.
            histogram[key & 255]++;
            histogram[256 + (key >>> 8 & 255)]++;
            histogram[512 + (key >>> 16 & 255)]++;
            histogram[768 + (key >>> 24)]++;
            changed |= key ^ keys[0];
        }

        int[] src = null, dest = work;
        for (int shift = 0; shift < Integer.SIZE; shift += Byte.SIZE) {
            if ((changed >>> shift & 255) == 0) continue;
            int base = (shift / 8) * 256;
            int next = 0;
            for (int i = base; i < base + 256; i++) {
                int size = histogram[i];
                histogram[i] = next;
                next += size;
            }
            for (int i = 0; i < n; i++) {
                int quad = src == null ? i : src[i];
                dest[histogram[base + (keys[quad] >>> shift & 255)]++] = quad;
            }
            src = dest;
            dest = dest == work ? order : work;
        }
        if (src != order) System.arraycopy(src, 0, order, 0, n);
    }

    private void merge(float[] input, int[] order, int n) {
        if (work.length < n) work = new int[input.length];
        distances = input;
        // fastutil 8.5.12 alternates source/destination and expects a populated support array.
        for (int i = 0; i < n; i++) order[i] = work[i] = i;
        IntArrays.mergeSort(order, 0, n, farFirst, work);
        distances = null;
    }

    private int compare(int a, int b) { return Float.compare(distances[b], distances[a]); }
}
