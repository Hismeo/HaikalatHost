package com.haikalat.host.renderer.scene;

import com.haikalat.host.renderer.api.input.FrameInput;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FrustumWindowTest {
    @Test void everyChangedSectionIsIncludedEvenAtLargeCoordinatesAndDifferentProjectionScales() {
        var frustum = new Frustum();
        var anchor = new Frustum();
        var window = new Frustum.Window();
        int tests = 0;
        for (int origin : new int[]{0, -12003, 1700000}) {
            for (int fov : new int[]{35, 70, 119}) {
                var frame = frame(origin, fov, 0);
                anchor.update(frame);
                window.anchor(anchor);
                assertTrue(window.covers(anchor));
                for (int i = 1; i < 75; i++) {
                    frustum.update(frame(origin, fov, i));
                    if (!window.covers(frustum)) continue;
                    tests++;
                    for (int x = origin-10; x <= origin+10; x++) {
                        for (int y = -4; y < 20; y++) {
                            for (int z = -origin-10; z <= -origin+10; z++) {
                                if (anchor.section(x,y,z) != frustum.section(x,y,z)) {
                                    assertTrue(window.nearEdge(x,y,z), "A changed cell escaped the window");
                                }
                            }
                        }
                    }
                }
                frustum.update(frame(origin, fov, 700));
                assertFalse(window.covers(frustum));
            }
        }
        assertTrue(tests > 20);
    }

    private static FrameInput frame(int origin, int fov, int step) {
        var projection = new Matrix4f().perspective((float)Math.toRadians(fov), 1.7f, .05f, 1024);
        var view = new Matrix4f().rotateX(.4f-step*.00035f).rotateY(1.31f+step*.001f);
        return new FrameInput(origin*16+.5+step*.002, 97.62, -origin*16+.5, 0, 0, 256, 16, -4, 20, true,
                view, projection, new Quaternionf(), 1, 2, true, false);
    }
}
