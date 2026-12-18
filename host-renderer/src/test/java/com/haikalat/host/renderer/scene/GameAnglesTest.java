package com.haikalat.host.renderer.scene;

import static org.junit.jupiter.api.Assertions.assertEquals;
import org.junit.jupiter.api.Test;

class GameAnglesTest {
    @Test void phaseRoundsTowardZeroAndWrapsNegativeTurns() {
        for (float angle : new float[] {-6.29f, -3.183f, -.00005f, 0, .1234f, 1.2345f, 8.34f}) {
            float phase = angle * 10430.378F;
            assertEquals(sample((int)phase), GameAngles.sin(angle));
            assertEquals(sample((int)(phase + 16384)), GameAngles.cos(angle));
        }
    }

    private static float sample(int phase) {
        return (float)Math.sin(Math.floorMod(phase,65536) * Math.PI * 2 / 65536);
    }
}
