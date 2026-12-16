package com.haikalat.host.bridge.command;

import java.nio.BufferOverflowException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.IdentityHashMap;
import java.util.Objects;

/**
 * CPU-only experiment for a closed set of known QUADS streams on the render thread.
 * The caller proves the complete workload fits, and performs the normal sort/draw at each drain.
 * A consumer is valid for one batch. A read-only draw view is borrowed only during its callback.
 */
final class ImmediateStreams {
    enum Format {
        NEW_ENTITY(36), PARTICLE(28), POSITION_COLOR(16);
        final int stride;
        Format(int stride) { this.stride = stride; }
    }

    /** One token per accepted RenderType identity. Never combine two tokens by matching format. */
    record Layer(Format format, boolean consolidate, boolean sorted) {
        Layer { Objects.requireNonNull(format); }
    }

    interface Sink { void draw(Layer layer, ByteBuffer vertices); }

    private static final class Slot {
        final ByteBuffer bytes;
        Writer active;
        Slot(int capacity) { bytes = ByteBuffer.allocateDirect(capacity).order(ByteOrder.LITTLE_ENDIAN); }
    }

    final class Writer {
        private final Slot slot;
        private final Layer layer;

        private Writer(Slot slot, Layer layer) {
            this.slot = slot;
            this.layer = layer;
        }

        void vertex(ByteBuffer source, int offset) { append(source, offset, layer.format.stride); }
        void quad(ByteBuffer source, int offset) { append(source, offset, 4 * layer.format.stride); }

        private void append(ByteBuffer source, int offset, int length) {
            checkOpen();
            if (slot.active != this) throw new IllegalStateException("Closed immediate writer");
            var out = slot.bytes;
            if (length != layer.format.stride && out.position() % length != 0)
                throw new IllegalStateException("Partial quad");
            if (length > out.remaining()) throw new BufferOverflowException();
            out.put(out.position(), source, offset, length);
            out.position(out.position() + length);
        }
    }

    private final Thread owner = Thread.currentThread();
    private final Sink sink;
    private final Slot shared;
    private final Slot[] ordered;
    private final IdentityHashMap<Layer, Slot> slots = new IdentityHashMap<>();
    private boolean drawing, failed;

    static ImmediateStreams open(boolean immediatelyFast, int capacity, Sink sink, Layer[] fixed, Layer[] dynamic) {
        if (immediatelyFast) return null;
        return new ImmediateStreams(capacity, sink, fixed, dynamic);
    }

    private ImmediateStreams(int capacity, Sink sink, Layer[] fixed, Layer[] dynamic) {
        this.sink = Objects.requireNonNull(sink);
        shared = new Slot(capacity);
        ordered = new Slot[fixed.length];
        for (int i = 0; i < fixed.length; i++) add(fixed[i], ordered[i] = new Slot(capacity));
        for (Layer key : dynamic) add(key, shared);
    }

    private void add(Layer key, Slot slot) {
        if (slots.put(Objects.requireNonNull(key), slot) != null) throw new IllegalArgumentException("Duplicate layer");
    }

    private void checkOpen() {
        if (Thread.currentThread() != owner || drawing || failed)
            throw new IllegalStateException("Unavailable immediate stream");
    }

    Writer getBuffer(Layer layer) {
        checkOpen();
        Slot slot = slots.get(layer);
        if (slot == null) throw new IllegalArgumentException("Unrecognized layer");
        if (slot.active != null) {
            if (slot.active.layer == layer && layer.consolidate) return slot.active;
            finish(slot);
        }
        return slot.active = new Writer(slot, layer);
    }

    void endBatch(Layer layer) {
        checkOpen();
        Slot slot = slots.get(layer);
        if (slot != null && slot.active != null && slot.active.layer == layer) finish(slot);
    }

    void endLastBatch() {
        checkOpen();
        finish(shared);
    }

    void endBatch() {
        endLastBatch();
        for (Slot slot : ordered) finish(slot);
    }

    private void finish(Slot slot) {
        if (slot.active == null) return;
        var layer = slot.active.layer;
        var bytes = slot.bytes;
        if (bytes.position() % (4 * layer.format.stride) != 0)
            throw new IllegalStateException("Truncated immediate quad");
        slot.active = null;
        if (bytes.position() == 0) return;
        drawing = true;
        try {
            sink.draw(layer, bytes.flip().asReadOnlyBuffer().order(bytes.order()));
        } catch (RuntimeException | Error e) {
            failed = true; // The callback may already have issued commands.
            throw e;
        } finally {
            bytes.clear();
            drawing = false;
        }
    }
}
