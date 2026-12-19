package com.haikalat.host.renderer.terrain.section;

import com.haikalat.host.renderer.api.input.SectionInput;
import com.haikalat.host.renderer.diagnostics.Counters;
import java.util.function.Consumer;

/** Sky, block and column activation usually report the same vertical range.
 * Invalidate immediately so a worker holding old light cannot publish. Only
 * the range already visited for this column is retained, never a world copy. */
public final class LightUpdates {
    private final SectionStore store;
    @FunctionalInterface public interface Invalidation {
        void changed(Section section, int sourceX, int sourceZ);
    }

    private final Invalidation invalidate;
    private int sourceX, sourceZ;
    private final Consumer<Section> visit = this::visit;

    private void visit(Section section) { invalidate.changed(section,sourceX,sourceZ); }
    private final Counters counters;
    private int columnX, columnZ, first=1, last;

    public LightUpdates(SectionStore store, Consumer<Section> invalidate, Counters counters) {
        this(store,(section,x,z) -> invalidate.accept(section),counters);
    }

    public LightUpdates(SectionStore store, Invalidation invalidate, Counters counters) {
        this.store=store;
        this.invalidate=invalidate;
        this.counters=counters;
    }

    public void reset() { first=1; last=0; }

    public void changed(int x, int y, int z, SectionInput capture) {
        counters.lightRegions++;
        int from=y-1, to=y+1;
        if (capture!=null) {
            // Reentrant model callbacks can mutate light between two snapshots.
            // Even columns outside the visible store can supply the border.
            reset();
        } else if (first<=last && x==columnX && z==columnZ && from<=last+1 && to>=first-1) {
            if (from>=first && to<=last) return;
            // A previously covered interval is at least three rows high.
            // A new three-row interval therefore extends just one of its ends.
            if (to>last) {
                from=last+1;
                last=to;
            } else {
                to=first-1;
                first=from;
            }
        } else {
            columnX=x;
            columnZ=z;
            first=from;
            last=to;
        }
        counters.lightRows+=to-from+1;
        sourceX=x;
        sourceZ=z;
        for (int dz=-1; dz<=1; dz++) for (int dx=-1; dx<=1; dx++) {
            if (capture!=null) capture.invalidateColumn(x+dx,z+dz);
            store.visitColumn(x+dx,z+dz,from,to,visit);
        }
    }
}
