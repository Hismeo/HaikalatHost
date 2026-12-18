package com.haikalat.host.renderer.terrain.schedule;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AdmissionWindowTest {
    @Test void completedWorkOnlyReleasesTwoMoreTicketsPerWorker() {
        var window=new AdmissionWindow();
        assertEquals(8,window.available(4,1,16,16));
        assertEquals(0,window.available(4,1,24,24));
        assertEquals(4,window.available(4,1,16,4));
        assertTrue(ReadySections.rank(3,4,-2)<ReadySections.rank(0,4,0));
        assertTrue(ReadySections.rank(17,4,-3)>ReadySections.rank(0,4,0));
    }

    @Test void workersGetEnoughWorkUntilTheNextFrameButNoUnboundedBacklog() {
        var w = new AdmissionWindow();
        assertEquals(12, w.available(8,2_000_000,0));
        for (int i=1; i<64; i++) w.frame(i*6_000_000L);
        assertEquals(24, w.available(8,2_000_000,0));
        assertEquals(5, w.available(8,2_000_000,19));
        assertEquals(0, w.available(8,2_000_000,32));
        assertEquals(32, w.available(8,1,0));
        assertEquals(8, w.available(8,14_000_000,0));
    }

    @Test void loadingPausesAreNotUsedAsTheFrameRate() {
        var w = new AdmissionWindow();
        w.frame(12);
        w.frame(1_000_000_012);
        assertEquals(12, w.available(4,1_000_000,0));
    }
}
