package com.haikalat.check.performance;

import net.minecraft.client.renderer.SectionOcclusionGraph;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

/** An accessor mixin on the graph would itself trigger the compatibility fallback under test. */
final class OcclusionStatus {
    private static final VarHandle INVALID, UPDATE, FRUSTUM_PENDING;

    static {
        try {
            var type = SectionOcclusionGraph.class;
            var lookup = MethodHandles.privateLookupIn(type, MethodHandles.lookup());
            INVALID = lookup.findVarHandle(type, "needsFullUpdate", boolean.class);
            UPDATE = lookup.findVarHandle(type, "fullUpdateTask", Future.class);
            FRUSTUM_PENDING = lookup.findVarHandle(type, "needsFrustumUpdate", AtomicBoolean.class);
        } catch (ReflectiveOperationException failure) {
            throw new ExceptionInInitializerError(failure);
        }
    }

    static boolean settled(SectionOcclusionGraph graph) {
        var update = (Future<?>) UPDATE.get(graph);
        if ((boolean) INVALID.get(graph) || update == null || !update.isDone()) return false;
        if (update.state() != Future.State.SUCCESS) throw new IllegalStateException("occlusion update failed");
        return !((AtomicBoolean) FRUSTUM_PENDING.get(graph)).get();
    }
}
