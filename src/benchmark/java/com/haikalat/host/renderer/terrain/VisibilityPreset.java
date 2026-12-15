package com.haikalat.host.renderer.terrain;

import com.haikalat.benchmark.api.BenchmarkPreset;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectListIterator;

import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicReference;

/** Exact ordered proof with scattered section references, alternating direction and occasional mesh replacement. */
public final class VisibilityPreset implements BenchmarkPreset {
    @Override public String id() { return "host-visibility"; }
    @Override public List<String> variants() { return List.of("section", "identity"); }

    @Override public Workload open(String variant) {
        return new Scan(switch (variant) {
            case "section" -> false;
            case "identity" -> true;
            default -> throw new IllegalArgumentException(variant);
        });
    }

    private static class Section {
        final AtomicReference<Object> compiled = new AtomicReference<>(new Object());

        Object getCompiled() { return compiled.get(); }
    }

    private static final class Scan implements Workload {
        private static final int SIZE = 2048;
        private final ObjectArrayList<Section> visible = new ObjectArrayList<>();
        private final ResidentRun<Section> forward = new ResidentRun<>(SIZE);
        private final ResidentRun<Section> backward = new ResidentRun<>(SIZE);
        private final boolean identity;
        private final Object replacement = new Object();
        private int frame;

        Scan(boolean identity) {
            this.identity = identity;
            // A 16-chunk view has 33 x 33 columns and 24 vertical sections. Select a scattered subset.
            for (int i = 0; i < 33 * 33 * 24; i++) visible.add(new Section());
            Collections.shuffle(visible, new Random(42));
            visible.size(SIZE);
            for (int i = 0; i < SIZE; i++) {
                capture(forward, visible.get(i));
                capture(backward, visible.get(SIZE - 1 - i));
            }
            for (int i = 0; i < 64; i++) validate(execute());
        }

        private void capture(ResidentRun<Section> run, Section section) {
            if (!run.append(section, section.getCompiled())) throw new IllegalStateException();
            if (run.size() == SIZE) run.publish(1, 0, 0, 0, SIZE, section, 0, 0, 0);
        }

        @Override public void reset() { frame = 0; }

        @Override public long execute() {
            int current = frame++;
            boolean reverse = (current & 1) != 0;
            boolean invalidate = (current % 17) == 0;
            var section = visible.get((current * 31) & (SIZE - 1));
            Object saved = section.getCompiled();
            if (invalidate) section.compiled.set(replacement);
            var run = reverse ? backward : forward;
            var iterator = visible.listIterator(reverse ? SIZE : 0);
            boolean match = identity ? run.consumeIfCurrent(iterator, reverse, Section::getCompiled) : scan(run, iterator, reverse);
            if (invalidate) section.compiled.set(saved);
            return (match ? 1L << 32 : 0) | iterator.nextIndex();
        }

        private static boolean scan(ResidentRun<Section> run, ObjectListIterator<Section> iterator, boolean reverse) {
            int start = iterator.nextIndex(), i = 0;
            while (reverse ? iterator.hasPrevious() : iterator.hasNext()) {
                Section entry = reverse ? iterator.previous() : iterator.next();
                if (entry.getClass() != Section.class || !run.matches(i++, entry, entry.getCompiled())) {
                    ResidentRun.rewind(iterator, start);
                    return false;
                }
            }
            return i == run.size();
        }

        @Override public void validate(long result) {
            boolean matches = (frame - 1) % 17 != 0;
            boolean reverse = ((frame - 1) & 1) != 0;
            if ((result >>> 32 != 0) != matches || (int) result != (reverse == matches ? 0 : SIZE)) {
                throw new IllegalStateException("Wrong visible sequence or fallback position");
            }
        }
    }
}
