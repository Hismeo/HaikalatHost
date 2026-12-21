package com.haikalat.host.renderer.terrain;

import com.haikalat.host.renderer.api.input.FrameInput;
import com.haikalat.host.renderer.api.input.OverlayInput;
import com.haikalat.host.renderer.api.input.SectionInput;
import com.haikalat.host.renderer.api.input.SectionInput.Change;
import com.haikalat.host.renderer.diagnostics.Counters;
import com.haikalat.host.renderer.scene.Frustum;
import com.haikalat.host.renderer.terrain.schedule.BuildScheduler;
import com.haikalat.host.renderer.terrain.section.LightUpdates;
import com.haikalat.host.renderer.terrain.section.SectionStore;
import com.haikalat.host.renderer.terrain.visibility.VisibleSections;

import static com.haikalat.host.renderer.api.input.SectionInput.Change.*;

/** Owner of game reads, column deltas and job admission. No upload or draw takes a SectionInput. */
public final class TerrainCollector {
    private final SectionStore store;
    private final VisibleSections visible;
    private final BuildScheduler scheduler;
    private final LightUpdates lights;
    private final SectionChanges.Sink apply = this::apply;
    private SectionChanges incoming = new SectionChanges(), reading = new SectionChanges();
    private SectionInput capture;
    private boolean unloadedDuringCapture, needsAdmission, selected;

    TerrainCollector(SectionStore store, VisibleSections visible, BuildScheduler scheduler, Counters counters) {
        this.store = store;
        this.visible = visible;
        this.scheduler = scheduler;
        lights = new LightUpdates(store, scheduler::relight, counters);
    }

    public void change(Change kind, int x, int y, int z) {
        // A synchronous geometry hook can change the exact section being captured. Invalidate
        // its borrowed column and ticket now, before that snapshot can reach a worker.
        if (capture != null) apply(kind, x, y, z);
        else incoming.add(kind, x, y, z);
    }

    private void apply(Change kind, int x, int y, int z) {
        if (capture != null && kind != LIGHT && kind != VISIBILITY) capture.invalidateColumn(x, z);
        switch (kind) {
            case LOAD -> {
                if (store.loaded(x, z) && capture != null) unloadedDuringCapture = true;
                scheduler.loaded(x, z);
            }
            case UNLOAD -> {
                if (capture != null) unloadedDuringCapture = true;
                store.unload(x, z);
            }
            case DIRTY, URGENT -> {
                var section = store.find(x, y, z);
                if (section != null) scheduler.dirty(section, kind == URGENT);
            }
            case LIGHT -> lights.changed(x, y, z, capture);
            case VISIBILITY -> visible.invalidate();
        }
    }

    /** Move CPU traversal ahead of the first graphics query. In-flight meshes can change
     * connectivity at beginUpload, so leave that case to the normal selection point. */
    public void prepare(FrameInput frame, SectionInput source, Frustum frustum) {
        selected = false;
        drain();
        store.synchronize(frame, source);
        frustum.update(frame);
        if (scheduler.building() == 0) visible.prepare(store, frame, frustum);
    }

    public void refreshColumns(FrameInput frame, SectionInput source) {
        // A callback can supply a different camera even without a column notification.
        // synchronize is a constant-time check for an unchanged view.
        drain();
        store.synchronize(frame, source);
    }

    private void drain() {
        if (!incoming.pending()) return;
        var previous = reading;
        reading = incoming;
        incoming = previous;
        lights.reset();
        reading.drain(apply);
    }

    public boolean select(FrameInput frame, Frustum frustum) {
        boolean changed = visible.update(store, frame, frustum);
        selected = true;
        return changed;
    }

    /** Only valid for geometry known to fit entirely inside the requested section. */
    public boolean occluded(FrameInput frame, int x, int y, int z) {
        var target = store.find(x,y,z);
        return target != null && target.row < 0 && target.alive && target.compiled && !target.dirty
                && selected && !pending() && visible.blocked(store,target,frame);
    }

    public boolean capture(FrameInput frame, SectionInput source, boolean reordered, Frustum frustum) {
        lights.reset();
        unloadedDuringCapture = false;
        capture = source;
        try {
            scheduler.update(frame, source, reordered);
        } finally {
            capture = null;
        }
        // A synchronous unload retires its mesh immediately. Drop the old draw
        // rows after the callback scope, before sorting or publishing entities.
        // Newly exposed rows join the next normal scheduling opportunity.
        boolean changed = unloadedDuringCapture && visible.update(store,frame,frustum);
        needsAdmission = changed && visible.nextDirty(0) >= 0;
        return changed || reordered;
    }

    public void debug(OverlayInput.SectionSink sink) {
        for (int i = 0; i < visible.size(); i++) {
            var s = visible.get(i);
            sink.section(s.x * 16, s.y * 16, s.z * 16, s.entrances, s.connectivity, s.compiled);
        }
    }

    boolean pending() {
        return incoming.pending() || reading.pending() || capture != null || needsAdmission || !visible.current(store);
    }
    boolean removed(int x, int z) { return incoming.removed(x, z) || reading.removed(x, z); }
}
