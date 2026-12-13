package com.haikalat.host.renderer.terrain;

import java.util.Arrays;
import java.util.ListIterator;

/**
 * Identity proof for a complete, ordered layer. The driver buffers belong to this layer alone.
 * A section rebuild changes the published mesh identity; an in-place upload, sorted-index
 * update, section reset or close retires a slot and changes its layer's epoch. No hash collisions.
 */
final class ResidentRun<T> {
    private final Object[] inputs;
    private int size, draws;
    private long epoch;
    private double cameraX, cameraY, cameraZ;
    private float lastX, lastY, lastZ;
    private T tail;

    ResidentRun(int capacity) {
        inputs = new Object[Math.multiplyExact(capacity, 2)];
    }

    /** Only before issuing a draw. A fallback may begin halfway through either traversal direction. */
    static void rewind(ListIterator<?> iterator, int start) {
        int distance = iterator.nextIndex() - start;
        // ObjectArrayList in 8.5.12 clamps back(n) using the remaining forward length.
        for (int i = 0; i < distance; i++) iterator.previous();
        for (int i = 0; i > distance; i--) iterator.next();
    }

    void reset() {
        Arrays.fill(inputs, 0, size * 2, null);
        tail = null;
        draws = size = 0;
    }

    /** Include empty sections: they can become visible without a change in list membership. */
    boolean append(Object section, Object compiled) {
        if (size * 2 == inputs.length) return false;
        inputs[size * 2] = section;
        inputs[size * 2 + 1] = compiled;
        size++;
        return true;
    }

    void publish(long epoch, double x, double y, double z, int count, T tail,
                 float lastX, float lastY, float lastZ) {
        if (tail == null || count <= 0 || count > size) throw new IllegalArgumentException("Incomplete terrain run");
        this.epoch = epoch;
        cameraX = x;
        cameraY = y;
        cameraZ = z;
        this.tail = tail;
        draws = count;
        this.lastX = lastX;
        this.lastY = lastY;
        this.lastZ = lastZ;
    }

    boolean eligible(long epoch, double x, double y, double z) {
        return tail != null && epoch == this.epoch && x == cameraX && y == cameraY && z == cameraZ;
    }

    boolean matches(int index, Object section, Object compiled) {
        return index < size && inputs[index * 2] == section && inputs[index * 2 + 1] == compiled;
    }

    int size() { return size; }
    int draws() { return draws; }
    T tail() { return tail; }
    float x() { return lastX; }
    float y() { return lastY; }
    float z() { return lastZ; }
}
