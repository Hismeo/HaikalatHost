package com.haikalat.host.minecraft.lifecycle;

import com.haikalat.host.renderer.api.frame.CpuFrames;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class WorldPageTest {
    @Test void aMovingCameraAndCancelledSecondFrameLeaveTheFirstViewIntact() {
        var frames = new CpuFrames<>(WorldPage::new);
        var camera = new Quaternionf().rotationY(1);
        var view = new Matrix4f().rotation(camera);
        var projection = new Matrix4f().scaling(2);
        long first = frames.acquire();
        var a = frames.write(first);
        a.camera(view, projection, camera);
        frames.publish(first);

        long second = frames.acquire();
        var b = frames.write(second);
        b.camera(view.identity(), projection.identity(), camera.identity());
        frames.release(second);

        var active = frames.read(first);
        assertEquals(new Matrix4f().rotation(new Quaternionf().rotationY(1)), active.view);
        assertEquals(new Matrix4f().scaling(2), active.projection);
        assertEquals(new Quaternionf().rotationY(1), active.rotation);
        assertNotSame(b.colors, active.colors);
        frames.release(first);
    }
}
