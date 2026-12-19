package com.haikalat.host.renderer.frame;

import com.haikalat.host.renderer.terrain.Inputs;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class FrameInputTest {
    @Test void unchangedCallbacksAllocateNoSnapshotAndEditsAffectOnlyLaterPasses() {
        var original = Inputs.frame(5, 6, 7);
        var view = new Matrix4f(original.view());
        var projection = new Matrix4f(original.projection());
        var orientation = new Quaternionf(original.rotation());
        assertSame(original, original.refresh(view, projection, orientation));

        projection.m00(3);
        var zoomed = original.refresh(view, projection, orientation);
        assertSame(original.view(), zoomed.view());
        assertSame(original.rotation(), zoomed.rotation());
        assertNotSame(original.projection(), zoomed.projection());
        assertNotSame(projection, zoomed.projection());
        assertSame(zoomed, zoomed.refresh(view, projection, orientation));

        view.m30(5);
        orientation.rotationX(.3f);
        var rotated = zoomed.refresh(view, projection, orientation);
        assertSame(zoomed.projection(), rotated.projection());
        assertNotSame(zoomed.view(), rotated.view());
        assertNotSame(zoomed.rotation(), rotated.rotation());
        projection.identity();
        view.identity();
        orientation.identity();
        assertEquals(3, rotated.projection().m00());
        assertEquals(5, rotated.view().m30());
        assertEquals(0, zoomed.view().m30());
        assertEquals(new Quaternionf().rotationX(.3f), rotated.rotation());
    }
}
