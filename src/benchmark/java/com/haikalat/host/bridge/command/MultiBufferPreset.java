package com.haikalat.host.bridge.command;

import com.haikalat.benchmark.api.BenchmarkPreset;
import com.haikalat.host.bridge.command.ImmediateStreams.Format;
import com.haikalat.host.bridge.command.ImmediateStreams.Layer;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.Random;

/** Real HQO1 sorting keys and reference indices. The RenderType sequence and vertex bytes are synthetic. */
public final class MultiBufferPreset implements BenchmarkPreset.WithInput {
    @Override public String id() { return "host-multibuffer"; }
    @Override public List<String> variants() { return List.of("vertices", "quads"); }

    @Override public Workload open(String variant, InputStream input) throws IOException {
        if (!variants().contains(variant)) throw new IllegalArgumentException(variant);
        var data = new DataInputStream(input);
        if (data.readInt() != 0x48514F31) throw new IOException("Expected HQO1 capture");
        int size = data.readInt();
        if (size < 1024 || size > 16_384) throw new IOException("Unsupported quad count " + size);
        float[][] keys = new float[64][size];
        int[][] reference = new int[64][size];
        for (int f = 0; f < keys.length; f++) {
            for (int i = 0; i < size; i++) keys[f][i] = data.readFloat();
            for (int i = 0; i < size; i++) reference[f][i] = data.readUnsignedShort();
        }
        if (data.read() != -1) throw new IOException("Trailing HQO1 data");
        return new Replay(keys, reference, variant.equals("quads"));
    }

    private static final class Replay implements Workload, ImmediateStreams.Sink {
        private static final Layer ENTITY = new Layer(Format.NEW_ENTITY, true, true);
        private static final Layer ITEM = new Layer(Format.NEW_ENTITY, true, false);
        private static final Layer PARTICLE = new Layer(Format.PARTICLE, true, false);
        private static final Layer HUD = new Layer(Format.POSITION_COLOR, true, false);
        private static final Layer[] ORDER = {PARTICLE, HUD, ENTITY, ITEM};
        private final ByteBuffer[] vertices;
        private final float[][] keys;
        private final int[][] reference;
        private final int[] order;
        private final QuadPermutation sorter = new QuadPermutation();
        private final ByteBuffer indices;
        private final ImmediateStreams streams;
        private final boolean bulk;
        private boolean verifying = true;
        private int frame, draws;
        private long bytes;

        Replay(float[][] keys, int[][] reference, boolean bulk) {
            this.keys = keys;
            this.reference = reference;
            this.bulk = bulk;
            order = new int[keys[0].length];
            indices = ByteBuffer.allocateDirect(order.length * QuadIndices.BYTES).order(ByteOrder.LITTLE_ENDIAN);
            vertices = new ByteBuffer[]{payload(PARTICLE, 864), payload(HUD, 32),
                    payload(ENTITY, order.length), payload(ITEM, 96)};
            streams = ImmediateStreams.open(false, vertices[2].remaining(), this,
                    new Layer[]{ENTITY, ITEM}, new Layer[]{PARTICLE, HUD});
            for (int i = 0; i < keys.length; i++) validate(execute());
            verifying = false;
        }

        private static ByteBuffer payload(Layer layer, int quads) {
            byte[] data = new byte[quads * layer.format().stride * 4];
            new Random(4709 + quads).nextBytes(data);
            return ByteBuffer.allocateDirect(data.length).put(data).flip();
        }

        @Override public void reset() { frame = 0; }

        @Override public long execute() {
            if (frame == keys.length) frame = 0;
            draws = 0;
            bytes = 0;
            int split = order.length / 2 * 4 * ENTITY.format().stride;
            emit(3, 0, vertices[3].limit()); // fixed slot, acquired before ENTITY
            emit(2, 0, split);
            emit(0, 0, vertices[0].limit());
            emit(2, split, vertices[2].limit());
            emit(1, 0, vertices[1].limit()); // shared slot change drains PARTICLE
            streams.endBatch();
            frame++;
            return bytes;
        }

        private void emit(int id, int from, int until) {
            var writer = streams.getBuffer(ORDER[id]);
            int stride = ORDER[id].format().stride;
            if (bulk) {
                for (int i = from; i < until; i += stride * 4) writer.quad(vertices[id], i);
            } else {
                for (int i = from; i < until; i += stride) writer.vertex(vertices[id], i);
            }
        }

        @Override public void draw(Layer layer, ByteBuffer data) {
            if (ORDER[draws] != layer || (verifying && data.mismatch(vertices[draws]) != -1))
                throw new IllegalStateException("Changed drain order or bytes at draw " + draws);
            draws++;
            bytes += data.remaining();
            if (layer.sorted()) {
                if (!QuadPermutation.stillOrdered(keys[frame], order)) sorter.sort(keys[frame], order);
                QuadIndices.write(indices, order);
            }
        }

        @Override public void validate(long result) {
            long expected = 0;
            for (var b : vertices) expected += b.remaining();
            if (draws != 4 || result != expected) throw new IllegalStateException("Missing immediate draw");
            int[] triangle = {0, 1, 2, 2, 3, 0};
            int at = 0;
            for (int quad : reference[frame - 1]) {
                for (int index : triangle) {
                    if (Short.toUnsignedInt(indices.getShort(at)) != quad * 4 + index)
                        throw new IllegalStateException("Wrong immediate order in frame " + frame + " at byte " + at);
                    at += 2;
                }
            }
        }
    }
}
