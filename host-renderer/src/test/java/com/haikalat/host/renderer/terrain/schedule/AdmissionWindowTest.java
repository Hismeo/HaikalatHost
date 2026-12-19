package com.haikalat.host.renderer.terrain.schedule;

import com.kaleblangley.haikalat.gpu.transfer.UploadBudget;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AdmissionWindowTest {
    @Test void newEdgesWaitOnlyUntilTheirFirstDeadline() {
        var window = new AdmissionWindow();
        long first = 100_000_000L;
        window.frame(first, 5, 2);
        assertEquals(0, window.edgeDeadline(first)); // initial load
        long step = first + 1_000_000L;
        window.frame(step, 6, 3);
        long until = window.edgeDeadline(step);
        assertEquals(step + 100_000_000L, until);
        assertEquals(until, window.edgeDeadline(step + 1));
        assertEquals(0, window.edgeDeadline(0));
        window.frame(step + 2, 7, 3);
        assertEquals(until, window.edgeDeadline(step)); // continuous movement
        window.frame(until, 7, 3);
        assertEquals(0, window.edgeDeadline(step));
        window.frame(until + 1, 40, 31);
        assertEquals(0, window.edgeDeadline(until + 1)); // teleport
    }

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

    @Test void onlyUnblockedFirstMeshesMayBorrowFromTheNextBatch() {
        var window = new AdmissionWindow();
        var budget = new UploadBudget(18, 4L<<20);
        assertEquals(18,window.captureLimit(8,budget,64*1024,false,0));
        assertEquals(18,window.captureLimit(8,budget,64*1024,false,10));
        assertEquals(23,window.captureLimit(8,budget,64*1024,false,23));
        assertEquals(32,window.captureLimit(8,budget,64*1024,false,80));
        assertEquals(16,window.captureLimit(8,budget,64*1024,true,80));
    }

    @Test void lookaheadRespectsBothTheByteEstimateAndTheWorkerLimit() {
        var window = new AdmissionWindow();
        var budget = new UploadBudget(32, 3L<<20);
        assertEquals(24,window.captureLimit(8,budget,256*1024,false,40));
        assertEquals(16,window.captureLimit(8,budget,512*1024,false,40));
        assertEquals(8,window.captureLimit(2,budget,64*1024,false,40));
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
