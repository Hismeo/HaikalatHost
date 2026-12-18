package com.haikalat.host.renderer.diagnostics;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TimingsTest {
    @Test void routeBoundariesKeepTheOutboundTailSeparateFromTheReturn() {
        var stats=new Counters();
        stats.afterCaptureStart.add(500);
        stats.markSectionTimings();
        stats.afterCaptureStart.add(100);
        stats.stampSections();
        stats.afterCaptureStart.add(10);
        stats.afterCaptureStart.add(20);
        stats.stampSections();
        stats.afterCaptureStart.add(200);
        String value=stats.sectionTimings();
        assertTrue(value.contains(" afterCaptureStartCount=4 afterCaptureStartNs=330 "));
        assertTrue(value.contains(" leg1.afterCaptureStartP95Ns=100"));
        assertTrue(value.contains(" leg2.afterCaptureStartP95Ns=20"));
        assertTrue(value.contains(" leg2.queueCount=0"));
        stats.markSectionTimings();
        assertFalse(stats.sectionTimings().contains("leg1."));
    }

    @Test void overwrittenIntervalsCannotBorrowObservationsFromALaterLeg() {
        var series=new Timings();
        var start=series.cursor();
        series.add(17);
        var end=series.cursor();
        for (int i=0;i<32768;i++) series.add(23);
        assertEquals(" oldCount=1 oldNs=17 oldRetained=0",series.between("old",start,end));
    }

    @Test void measuredWindowSurvivesRingWrapWithoutIncludingWarmup() {
        var timing = new Timings();
        for (int i=0;i<32764;i++) timing.add(9999);
        timing.mark();
        assertEquals(" qCount=0",timing.sinceMark("q"));
        for (int i=1;i<=10;i++) timing.add(i);
        assertEquals(" qCount=10 qNs=55 qP50Ns=5 qP95Ns=10",timing.sinceMark("q"));
        assertTrue(timing.report("q").contains("qP50Ns=9999"));
    }
    @Test void countersAndWindowAreIndependent() {
        var timing=new Timings();
        assertEquals(" waitCount=0",timing.report("wait"));
        for(int i=1;i<=100;i++) timing.add(i);
        assertEquals(5050,timing.total());
        assertTrue(timing.report("wait").contains("waitP50Ns=50 waitP95Ns=95"));
        for(int i=0;i<32768;i++) timing.add(9);
        assertEquals(32868,timing.count());
        assertTrue(timing.report("wait").contains("waitP50Ns=9 waitP95Ns=9"));
        assertThrows(IllegalArgumentException.class,()->timing.add(-1));
    }
}
