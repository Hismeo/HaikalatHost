package com.haikalat.host.renderer.terrain;

import java.util.Arrays;
import java.util.ListIterator;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Resident draw state for a complete, ordered layer. The driver buffers belong to this layer alone.
 * A section rebuild changes the published mesh identity; an in-place upload, sorted-index
 * update, section reset or close retires a slot and changes its layer's epoch. No hash collisions.
 */
final class ResidentRun<T> {
    private final Object[] inputs;
    private final boolean[] skipped;
    private final int[] origins;
    private int size, draws;
    private long epoch;
    private double cameraX, cameraY, cameraZ;
    private float lastX, lastY, lastZ;
    private T tail;

    ResidentRun(int capacity) {
        this(capacity, capacity);
    }

    /** VisibleLayers owns the section and publication references once for all ordered layers. */
    static <T> ResidentRun<T> projected(int capacity) {
        return new ResidentRun<>(capacity, 0);
    }

    private ResidentRun(int capacity, int tracked) {
        inputs = new Object[Math.multiplyExact(tracked, 2)];
        skipped = new boolean[tracked];
        origins = new int[Math.multiplyExact(capacity, 3)];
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
        skipped[size] = false;
        size++;
        return true;
    }

    /** This entry contributed no draw. An uploaded or retired draw never qualifies by accident. */
    void markEmpty() {
        skipped[size - 1] = true;
    }

    /**
     * Only call getCompiled on the exact stock sections previously recorded. Read every
     * publication again, including sections that were empty at the time of submission.
     */
    <S> boolean consumeIfCurrent(ListIterator<S> sections, boolean reverse, Function<S, ?> getCompiled) {
        return consumeIfCurrent(sections, reverse, getCompiled, null);
    }

    <S, M> boolean consumeIfCurrent(ListIterator<S> sections, boolean reverse,
                                    Function<S, M> getCompiled, Predicate<M> stillEmpty) {
        if (tail == null) return false;
        int start = sections.nextIndex(), i = 0;
        while (reverse ? sections.hasPrevious() : sections.hasNext()) {
            S section = reverse ? sections.previous() : sections.next();
            if (i == size || section != inputs[2 * i]) {
                rewind(sections, start);
                return false;
            }
            M mesh = getCompiled.apply(section);
            if (mesh != inputs[2 * i + 1]) {
                // Rebuilding a section may only add geometry to another layer. A replacement
                // that is also empty leaves the commands, offsets, and last VBO untouched.
                if (stillEmpty == null || !skipped[i] || !stillEmpty.test(mesh)) {
                    rewind(sections, start);
                    return false;
                }
                inputs[2 * i + 1] = mesh;
            }
            i++;
        }
        if (i == size) return true;
        rewind(sections, start);
        return false;
    }

    /** Draw order omits empty sections. Keep the original block positions, never rounded floats. */
    void origin(int draw, int x, int y, int z) {
        int i = draw * 3;
        origins[i] = x;
        origins[i + 1] = y;
        origins[i + 2] = z;
    }

    void writeOffsets(SolidDrawBatch batch, double x, double y, double z) {
        batch.writeOffsets(origins, draws, x, y, z);
    }

    void publish(long epoch, double x, double y, double z, int count, T tail,
                 float lastX, float lastY, float lastZ) {
        int available = inputs.length == 0 ? origins.length / 3 : size;
        if (tail == null || count <= 0 || count > available) throw new IllegalArgumentException("Incomplete terrain run");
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
        return geometryEligible(epoch) && sameCamera(x, y, z);
    }

    boolean geometryEligible(long epoch) { return tail != null && epoch == this.epoch; }

    boolean sameCamera(double x, double y, double z) {
        return x == cameraX && y == cameraY && z == cameraZ;
    }

    boolean sameCell(double x, double y, double z) {
        return QuadFaces.cell(x) == QuadFaces.cell(cameraX) && QuadFaces.cell(y) == QuadFaces.cell(cameraY)
                && QuadFaces.cell(z) == QuadFaces.cell(cameraZ);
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
