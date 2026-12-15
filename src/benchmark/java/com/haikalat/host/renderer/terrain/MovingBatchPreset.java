package com.haikalat.host.renderer.terrain;

import com.haikalat.benchmark.api.BenchmarkPreset;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.atomic.AtomicReference;

/** Continuous sub-block motion, with mesh churn at a fixed cadence and an independent byte oracle. */
public final class MovingBatchPreset implements BenchmarkPreset {
    @Override public String id() { return "host-moving-batch"; }
    @Override public List<String> variants() { return List.of("rebuild", "offsets", "publish", "empty"); }

    @Override public Workload open(String variant) {
        return switch (variant) {
            case "rebuild" -> new Motion(false, false, false);
            case "offsets" -> new Motion(true, false, false);
            case "publish" -> new Motion(true, true, false);
            case "empty" -> new Motion(true, true, true);
            default -> throw new IllegalArgumentException(variant);
        };
    }

    private record Section(int x, int y, int z, int count, int first, int base, AtomicReference<Object> mesh) {
        Object getCompiled() { return mesh.get(); }
    }

    private static final class Motion implements Workload {
        private static final int SIZE = 2_048;
        private final Section[] sections = new Section[SIZE];
        private final ObjectArrayList<Section> visible = ObjectArrayList.wrap(sections);
        private final ByteBuffer commands = nativeBuffer(20), offsets = nativeBuffer(16);
        private final SolidDrawBatch batch = new SolidDrawBatch(SIZE, commands, offsets, false);
        private final ResidentRun<Section> run = new ResidentRun<>(SIZE);
        private static final Object AIR = new Object(), OTHER_LAYER = new Object();
        private final boolean incremental, publications, acceptEmpty;
        private int frame, rebuilds;
        private double x, y, z;

        private static ByteBuffer nativeBuffer(int stride) {
            return ByteBuffer.allocateDirect(SIZE * stride).order(ByteOrder.nativeOrder());
        }

        Motion(boolean incremental, boolean publications, boolean acceptEmpty) {
            this.incremental = incremental;
            this.publications = publications;
            this.acceptEmpty = acceptEmpty;
            var rng = new SplittableRandom(42);
            for (int i = 0; i < SIZE; i++) {
                sections[i] = new Section(-29_990_000 + 16 * rng.nextInt(-16, 17),
                        16 * rng.nextInt(-4, 20), 29_900_000 + 16 * rng.nextInt(-16, 17),
                        i % 4 == 0 ? 0 : 6 * rng.nextInt(1, 4097), 6 * i, 4 * rng.nextInt(750_000),
                        new AtomicReference<>(new Object()));
            }
            for (int i = 0; i < 33; i++) validate(execute());
        }

        @Override public void reset() {
            frame = rebuilds = 0;
            run.reset();
        }

        @Override public long execute() {
            long epoch = frame / 16;
            double progress = (frame++ & 1023) * 0.0013;
            x = -29_990_035.125 + progress;
            y = 72.25 - progress;
            z = 29_900_042.5 - progress;
            Section last = null;
            int count = 0;
            if (publications) {
                for (int i = 0; i < 12; i++) {
                    var mesh = sections[((frame * 31 + i) * 4) & (SIZE - 1)].mesh;
                    mesh.set(mesh.get() == AIR ? OTHER_LAYER : AIR);
                }
            }
            boolean valid = incremental && run.geometryEligible(epoch) && run.size() == SIZE;
            if (valid) {
                valid = acceptEmpty ? run.consumeIfCurrent(visible.listIterator(SIZE), true, Section::getCompiled,
                        mesh -> mesh == AIR || mesh == OTHER_LAYER)
                        : run.consumeIfCurrent(visible.listIterator(SIZE), true, Section::getCompiled);
            }
            if (valid) {
                count = run.draws();
                last = run.tail();
                run.writeOffsets(batch, x, y, z);
            } else {
                rebuilds++;
                batch.reset();
                run.reset();
                for (int i = SIZE - 1; i >= 0; i--) {
                    Section s = sections[i];
                    run.append(s, s.getCompiled());
                    if (s.count == 0) {
                        if (acceptEmpty) run.markEmpty();
                        continue;
                    }
                    if (incremental) run.origin(count, s.x, s.y, s.z);
                    batch.appendIndexed(s.count, s.first, s.base, s.x, s.y, s.z, x, y, z);
                    count++;
                    last = s;
                }
                batch.commandsForUpload();
            }
            batch.offsetsForUpload();
            run.publish(epoch, x, y, z, count, last, batch.x(count - 1), batch.y(count - 1), batch.z(count - 1));
            return commands.remaining() + offsets.remaining();
        }

        @Override public void validate(long result) {
            // The previous production artifact used a padded vec4. Accept it for --jar-a
            // only when all padding and every attribute agree with the independent oracle.
            int stride = offsets.remaining() == run.draws() * 16 ? 16 : 12;
            int count = 0;
            for (int i = SIZE - 1; i >= 0; i--) {
                Section s = sections[i];
                if (s.count == 0) continue;
                int c = 20 * count, o = stride * count;
                if (commands.getInt(c) != s.count || commands.getInt(c + 4) != 1 || commands.getInt(c + 8) != s.first
                        || commands.getInt(c + 12) != s.base || commands.getInt(c + 16) != count
                        || offsets.getInt(o) != Float.floatToRawIntBits((float) (s.x - x))
                        || offsets.getInt(o + 4) != Float.floatToRawIntBits((float) (s.y - y))
                        || offsets.getInt(o + 8) != Float.floatToRawIntBits((float) (s.z - z))
                        || stride == 16 && offsets.getInt(o + 12) != 0) {
                    throw new IllegalStateException("Incorrect moving draw " + count);
                }
                count++;
            }
            if (result != count * (20L + stride) || count != run.draws() || run.tail() != sections[1]
                    || rebuilds != (incremental && (!publications || acceptEmpty) ? (frame + 15) / 16 : frame)) {
                throw new IllegalStateException("Invalid draw extent, tail or rebuild count");
            }
        }
    }
}
