package com.haikalat.host.renderer.terrain.batch;

import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FaceCullStateTest {
    @Test void aPageWithAnOversizedDrawRetainsFullWidthIndices() {
        assertEquals(java.nio.ByteOrder.nativeOrder()==java.nio.ByteOrder.LITTLE_ENDIAN,
                TerrainBatch.narrowIndices(16383*6));
        assertFalse(TerrainBatch.narrowIndices(16384*6));
        assertFalse(TerrainBatch.narrowIndices(20000*6));
    }

    @Test void acceptsOrdinaryViewButRejectsMirrorsOrSkew() {
        var perspective = new Matrix4f().perspective(1.2f, 1.77f, .05f, 1024);
        assertTrue(FaceCullState.ordinary(perspective));
        assertTrue(FaceCullState.ordinary(new Matrix4f(perspective).rotateXYZ(.8f, -2.5f, -.04f)));
        assertFalse(FaceCullState.ordinary(new Matrix4f(perspective).scale(-1,1,1)));
        assertFalse(FaceCullState.ordinary(new Matrix4f(perspective).translate(1,1,0)));
        assertFalse(FaceCullState.ordinary(new Matrix4f(perspective).m20(.2f)));
        assertFalse(FaceCullState.ordinary(new Matrix4f().ortho(-1,1,-1,1,.01f,1024)));
        assertFalse(FaceCullState.ordinary(new Matrix4f(perspective).m02(Float.NaN)));
    }

    @Test void changingCellsOrWindingRewritesTheOutputEvenWithoutARebuiltTable() {
        var state = new FaceCullState();
        state.uploaded();
        assertTrue(state.prepare(true));
        state.submitted();
        assertFalse(state.prepare(true));
        state.eyeCell.z += 16;
        assertTrue(state.prepare(true));
        state.submitted();
        assertTrue(state.prepare(false));
        state.submitted();
        state.eyeCell.z += 16;
        assertFalse(state.prepare(false));
        assertTrue(state.prepare(true));
        state.submitted();
        state.uploaded();
        assertTrue(state.prepare(true));
    }

    @Test void partialFiltersRequireExactlyOnePendingPatchAndTheSameFaceMask() {
        var state = new FaceCullState();
        state.patched(3);
        assertTrue(state.prepare(true));
        assertEquals(0,state.partialCount());
        state.submitted();
        state.patched(2);
        assertTrue(state.prepare(true));
        assertEquals(2,state.partialCount());
        state.submitted();
        assertFalse(state.prepare(true));
        state.patched(1);
        state.eyeCell.x += 16;
        assertTrue(state.prepare(true));
        assertEquals(0,state.partialCount());
        state.submitted();
        state.patched(2);
        assertTrue(state.prepare(false));
        assertEquals(0,state.partialCount());
        state.submitted();
        state.patched(3);
        state.patched(4);
        assertTrue(state.prepare(false));
        assertEquals(0,state.partialCount());
        state.submitted();
        state.patched(5);
        assertTrue(state.prepare(false));
        assertEquals(5,state.partialCount());
        // A failed command buffer cannot certify edits from that submission.
        assertTrue(state.prepare(false));
        assertEquals(0,state.partialCount());
        state.submitted();
        assertFalse(state.prepare(false));
    }

    @Test void noCacheHitAfterUncommittedRewrite() {
        var state = new FaceCullState();
        assertTrue(state.prepare(true));
        state.submitted();
        assertTrue(state.prepare(false));
        assertTrue(state.prepare(true));
        state.submitted();
        assertFalse(state.prepare(true));
    }
}
