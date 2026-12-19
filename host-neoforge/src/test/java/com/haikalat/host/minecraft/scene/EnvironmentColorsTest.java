package com.haikalat.host.minecraft.scene;

import com.haikalat.host.renderer.api.frame.CpuFrames;
import org.joml.Vector4f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class EnvironmentColorsTest {
    @Test void aDimensionReusingOneColorArrayCannotOverwriteAnEarlierFrame() {
        var frames = new CpuFrames<>(Environment.Colors::new);
        float[] shared = {1, .25f, 0, .5f};
        long first = frames.acquire();
        var sunset = frames.write(first).sunrise(shared);
        frames.publish(first);
        long second = frames.acquire();
        shared[0] = .75f;
        shared[3] = 0;
        var dawn = frames.write(second).sunrise(shared);
        frames.publish(second);
        frames.read(first);
        assertEquals(new Vector4f(1, .25f, 0, .5f), sunset);
        frames.release(first);
        frames.read(second);
        assertEquals(new Vector4f(.75f, .25f, 0, 0), dawn);
        frames.release(second);
        long night = frames.acquire();
        assertNull(frames.write(night).sunrise(null));
        frames.release(night);
    }
}
