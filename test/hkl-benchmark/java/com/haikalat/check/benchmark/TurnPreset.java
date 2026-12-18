package com.haikalat.check.benchmark;

import com.haikalat.benchmark.api.BenchmarkPreset;
import com.haikalat.host.renderer.api.input.FrameInput;
import com.haikalat.host.renderer.api.input.SectionInput;
import com.haikalat.host.renderer.diagnostics.Counters;
import com.haikalat.host.renderer.scene.Frustum;
import com.haikalat.host.renderer.terrain.section.Section;
import com.haikalat.host.renderer.terrain.section.SectionStore;
import com.haikalat.host.renderer.terrain.visibility.VisibleSections;
import org.joml.Matrix4f;
import org.joml.Quaternionf;

/** One operation advances 120 views through a radius-16, open visibility graph. No game or GL. */
public final class TurnPreset implements BenchmarkPreset {
    @Override public String id() { return "host-turn"; }

    @Override public Workload open(String variant) {
        if (!variant.equals("default")) throw new IllegalArgumentException(variant);
        return new Turn();
    }

    private static final class Turn implements Workload, SectionInput {
        private final FrameInput[] frames = new FrameInput[120];
        private final SectionStore store = new SectionStore(s -> { throw new AssertionError("Unexpected geometry"); });
        private final VisibleSections list = new VisibleSections(new Counters());
        private final Frustum frustum = new Frustum();
        private final long expected;

        private Turn() {
            var full = frame(new Matrix4f(), new Matrix4f().ortho(-4096,4096,-4096,4096,-4096,4096));
            store.synchronize(full, this);
            frustum.update(full);
            list.update(store, full, frustum);
            Section[] reachable = new Section[list.size()];
            if (reachable.length < 12000) throw new AssertionError("Insufficient test volume");
            for (int i = 0; i < reachable.length; i++) {
                var s = reachable[i] = list.get(i);
                s.compiled = true;
                s.dirty = false;
            }
            float radians = (float)Math.PI / 180;
            long check = 1;
            for (int i = 0; i < frames.length; i++) {
                var view = new Matrix4f().rotateX(38.25f*radians).rotateY((80.85f+i*.16f)*radians);
                var projection = new Matrix4f().perspective(70*radians, 16f/9, .05f, 1024);
                frames[i] = frame(view, projection);
                frustum.update(frames[i]);
                list.update(store, frames[i], frustum);
                // Independent full scan, with identity and order checked outside the timed operation.
                int next = 0;
                for (Section s : reachable) {
                    if (!frustum.section(s.x, s.y, s.z)) continue;
                    if (next >= list.size() || list.get(next) != s || s.row != next) {
                        throw new AssertionError("Different visibility or order at frame " + i + " row " + next);
                    }
                    next++;
                }
                if (next != list.size()) throw new AssertionError("Extra visible cells at frame " + i);
                check = check * 31 + next;
            }
            expected = check;
        }

        private static FrameInput frame(Matrix4f view, Matrix4f projection) {
            return new FrameInput(.5,97.62,.5,0,0,256,16,-4,20,true,view,projection,
                    new Quaternionf(),1,2,true,false);
        }

        @Override public long execute() {
            long check = 1;
            for (var frame : frames) {
                frustum.update(frame);
                list.update(store, frame, frustum);
                check = check * 31 + list.size();
            }
            return check;
        }

        @Override public void validate(long result) {
            if (result != expected) throw new AssertionError("Visibility checksum mismatch");
        }

        @Override public boolean loaded(int x,int z) { return true; }
        @Override public long knownAir(int x,int z,int bottom,int count) { return -1L; }
        @Override public boolean lightReady(int x,int y,int z) { return true; }
        @Override public void beginCapture() { throw new AssertionError(); }
        @Override public Snapshot capture(int x,int y,int z) { throw new AssertionError(); }
        @Override public void endCapture() { throw new AssertionError(); }
    }
}
