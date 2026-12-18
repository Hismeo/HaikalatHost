package com.haikalat.host.renderer.terrain.schedule;

import com.kaleblangley.haikalat.gpu.transfer.UploadBudget;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AdmissionWindowTest {
    @Test void dispatchBurstIsIndependentOfBacklogCapacity() {
        var window = new AdmissionWindow();
        var budget = new UploadBudget(64,4L<<20);
        assertEquals(8,window.captureLimit(1,budget,1024,false));
        assertEquals(32,window.captureLimit(32,budget,1024,false));
        assertEquals(16,window.captureLimit(8,budget,1024,true));
        assertTrue(window.captureLimit(8,budget,1024,true) < window.available(8,1,0));
    }

    @Test void idleWorkersCanUseTheNextBatchWithinTimeAndByteEstimates() {
        var window = new AdmissionWindow();
        var budget = new UploadBudget(30, 3L<<20);
        assertEquals(30,window.captureLimit(8,budget,64*1024,false));
        assertEquals(24,window.captureLimit(8,budget,128*1024,false));
        assertEquals(16,window.captureLimit(8,budget,512*1024,false));
        assertEquals(16,window.captureLimit(8,budget,64*1024,true));
    }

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
