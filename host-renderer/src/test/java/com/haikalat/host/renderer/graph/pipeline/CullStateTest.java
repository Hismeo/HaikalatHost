package com.haikalat.host.renderer.graph.pipeline;

import org.junit.jupiter.api.Test;

import static com.haikalat.host.renderer.graph.pipeline.CullState.Operation.*;
import static org.junit.jupiter.api.Assertions.*;

class CullStateTest {
    private final CullState state = new CullState();

    @Test void partialUploadCannotClaimHiddenRowsWereReset() {
        state.uploaded();
        state.prepare(true);
        state.submitted();
        state.patched();
        assertTrue(state.prepare(false));
        assertEquals(SHOW_ALL, state.operation());
        state.submitted();
        assertFalse(state.prepare(false));
        state.patched();
        assertTrue(state.prepare(true));
        assertEquals(CULL, state.operation());
    }

    @Test void reuseRequiresACompleteDispatchOnTheSameTable() {
        state.uploaded();
        assertTrue(state.prepare(true));
        assertEquals(CULL, state.operation());
        state.submitted();
        assertFalse(state.prepare(true));
        assertEquals(REUSE, state.operation());
        state.submitted();
        state.matrix().m30(Float.MIN_NORMAL);
        assertTrue(state.prepare(true));
        state.submitted();
        state.uploaded();
        assertTrue(state.prepare(true));
    }

    @Test void failedOrAbandonedDispatchPoisonsThePreviousResult() {
        state.uploaded();
        state.prepare(true);
        state.submitted();
        state.matrix().translate(1, 2, 3);
        assertTrue(state.prepare(true));
        state.matrix().identity();
        assertTrue(state.prepare(true));
        assertTrue(state.prepare(true));
        state.submitted();
        assertFalse(state.prepare(true));
    }

    @Test void unsupportedClipAndInvalidMatricesRestoreVisibleInstancesExactlyOnce() {
        state.uploaded();
        assertFalse(state.prepare(false));
        assertTrue(state.prepare(true));
        state.submitted();
        assertTrue(state.prepare(false));
        assertEquals(SHOW_ALL, state.operation());
        state.submitted();
        state.matrix().m11(Float.NaN);
        assertFalse(state.prepare(true));
        state.matrix().identity();
        assertTrue(state.prepare(true));
        state.submitted();
        state.matrix().m33(Float.POSITIVE_INFINITY);
        assertTrue(state.prepare(true));
        assertEquals(SHOW_ALL, state.operation());
    }
}
