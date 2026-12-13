package com.haikalat.host.renderer.terrain;

import com.haikalat.benchmark.api.BenchmarkPreset;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.SplittableRandom;

/** Runs the production resident draw encoder without Minecraft, LWJGL or a graphics context. */
public final class SolidDrawBatchPreset implements BenchmarkPreset {
    private static final int CAPACITY = 4096;
    private static final int SIZE = 1536;
    private static final double CAMERA_X = -30_000_000.25;
    private static final double CAMERA_Y = 78.125;
    private static final double CAMERA_Z = 29_999_000.5;

    @Override public String id() { return "host-solid-batch"; }
    @Override public List<String> variants() { return List.of("direct", "mdi", "ordered", "resident"); }

    @Override
    public Workload open(String variant) {
        boolean direct = switch (variant) {
            case "direct" -> true;
            case "mdi", "ordered", "resident" -> false;
            default -> throw new IllegalArgumentException(variant);
        };
        var draws = new SolidDrawBatch(CAPACITY, nativeBuffer(CAPACITY * 20), nativeBuffer(CAPACITY * 16), direct);
        var random = new SplittableRandom(42);
        var sections = new Section[CAPACITY];
        for (int i = 0; i < sections.length; i++) {
            sections[i] = new Section(6 * random.nextInt(1, 65537), 4 * random.nextInt(750_000),
                    -30_000_000 + 16 * random.nextInt(-32, 33), 16 * random.nextInt(-4, 20),
                    29_999_000 + 16 * random.nextInt(-32, 33));
        }
        boolean resident = variant.equals("resident");
        var workload = new BatchWorkload(draws, sections, direct, resident || variant.equals("ordered"));
        for (int count : new int[] {1, CAPACITY, 3, 0, SIZE}) {
            workload.validate(count, workload.execute(count));
        }
        return resident ? new ReplayWorkload(workload) : workload;
    }

    private static ByteBuffer nativeBuffer(int capacity) {
        return ByteBuffer.allocateDirect(capacity).order(ByteOrder.nativeOrder());
    }

    private record Section(int indexCount, int baseVertex, int x, int y, int z) {}

    /**
     * Same result and order as "ordered". Revalidate every entry; invalidate every 16th frame.
     * Only the CPU proof and encoding are timed, not GL uploads or GPU execution.
     */
    private static final class ReplayWorkload implements Workload {
        private final BatchWorkload batch;
        private final ResidentRun<Section> stream = new ResidentRun<>(CAPACITY);
        private final Object[] meshes = new Object[SIZE];
        private long frames, rebuilt;

        ReplayWorkload(BatchWorkload batch) {
            this.batch = batch;
            for (int i = 0; i < SIZE; i++) meshes[i] = new Object();
        }

        @Override public void reset() {
            frames = rebuilt = 0;
            stream.reset();
        }

        @Override public long execute() {
            long epoch = frames++ / 16;
            if (stream.eligible(epoch, CAMERA_X, CAMERA_Y, CAMERA_Z) && stream.size() == SIZE) {
                int i = 0;
                while (i < SIZE && stream.matches(i, batch.sections[SIZE - 1 - i], meshes[SIZE - 1 - i])) i++;
                if (i == SIZE) return (long) batch.commands.remaining() + batch.offsets.remaining();
            }
            rebuilt++;
            stream.reset();
            long bytes = batch.execute();
            for (int i = SIZE - 1; i >= 0; i--) stream.append(batch.sections[i], meshes[i]);
            stream.publish(epoch, CAMERA_X, CAMERA_Y, CAMERA_Z, SIZE, batch.sections[0],
                    batch.draws.x(SIZE - 1), batch.draws.y(SIZE - 1), batch.draws.z(SIZE - 1));
            return bytes;
        }

        @Override public void validate(long result) {
            batch.validate(result);
            if (rebuilt != (frames + 15) / 16 || stream.draws() != SIZE || stream.tail() != batch.sections[0]) {
                throw new IllegalStateException("Resident run missed an invalidation or rebuilt a valid layer");
            }
        }
    }

    private static final class BatchWorkload implements Workload {
        private final SolidDrawBatch draws;
        private final Section[] sections;
        private final boolean direct, ordered;
        private ByteBuffer commands;
        private ByteBuffer offsets;

        BatchWorkload(SolidDrawBatch draws, Section[] sections, boolean direct, boolean ordered) {
            this.draws = draws;
            this.sections = sections;
            this.direct = direct;
            this.ordered = ordered;
        }

        @Override public long execute() { return execute(SIZE); }
        @Override public void validate(long result) { validate(SIZE, result); }

        long execute(int count) {
            draws.reset();
            for (int i = 0; i < count; i++) {
                Section section = sections[ordered ? count - i - 1 : i];
                if (ordered) {
                    // Match the reverse iterator and an arbitrary offset into the resident short-index buffer.
                    draws.appendIndexed(section.indexCount, section.baseVertex / 4 * 6, section.baseVertex,
                            section.x, section.y, section.z, CAMERA_X, CAMERA_Y, CAMERA_Z);
                } else {
                    draws.append(section.indexCount, section.baseVertex, section.x, section.y, section.z,
                            CAMERA_X, CAMERA_Y, CAMERA_Z);
                }
            }
            if (!direct) {
                commands = draws.commandsForUpload();
                offsets = draws.offsetsForUpload();
                return (long) commands.remaining() + offsets.remaining();
            }
            long indices = 0;
            double position = 0;
            for (int i = 0; i < count; i++) {
                indices += draws.indexCount(i) + draws.baseVertex(i);
                position += (double) draws.x(i) + draws.y(i) + draws.z(i);
            }
            return indices ^ Double.doubleToRawLongBits(position);
        }

        void validate(int count, long result) {
            long indices = 0;
            double position = 0;
            for (int i = 0; i < count; i++) {
                Section reference = sections[ordered ? count - 1 - i : i];
                float x = (float) (reference.x - CAMERA_X);
                float y = (float) (reference.y - CAMERA_Y);
                float z = (float) (reference.z - CAMERA_Z);
                if (direct) {
                    if (draws.indexCount(i) != reference.indexCount || draws.baseVertex(i) != reference.baseVertex
                            || !same(draws.x(i), x) || !same(draws.y(i), y) || !same(draws.z(i), z)) {
                        throw new IllegalStateException("Incorrect direct draw " + i);
                    }
                } else {
                    int command = i * 20, offset = i * 16;
                    int firstIndex = ordered ? reference.baseVertex * 3 / 2 : 0;
                    if (commands.getInt(command) != reference.indexCount || commands.getInt(command + 4) != 1
                            || commands.getInt(command + 8) != firstIndex || commands.getInt(command + 12) != reference.baseVertex
                            || commands.getInt(command + 16) != 0 || !same(offsets.getFloat(offset), x)
                            || !same(offsets.getFloat(offset + 4), y) || !same(offsets.getFloat(offset + 8), z)
                            || offsets.getInt(offset + 12) != 0) {
                        throw new IllegalStateException("Incorrect indirect draw " + i);
                    }
                }
                indices += reference.indexCount + reference.baseVertex;
                position += (double) x + y + z;
            }
            if ((!direct && (commands.remaining() != count * 20 || offsets.remaining() != count * 16))
                    || result != (direct ? indices ^ Double.doubleToRawLongBits(position) : count * 36L)) {
                throw new IllegalStateException("Wrong batch extent or checksum");
            }
        }

        private static boolean same(float actual, float expected) {
            return Float.floatToRawIntBits(actual) == Float.floatToRawIntBits(expected);
        }
    }
}
