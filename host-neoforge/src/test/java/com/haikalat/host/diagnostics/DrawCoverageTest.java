package com.haikalat.host.diagnostics;

import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class DrawCoverageTest {
    @Test void aRendererMayHandleOneObjectAndDelegateAnother() {
        var coverage = new DrawCoverage(true);
        coverage.entities.route(String.class, true);
        coverage.entities.route(String.class, false);
        coverage.layers.route(String.class, true);
        var report = new ArrayList<String>();
        coverage.finish(report::add);
        assertEquals(List.of("entity type=java.lang.String handled=1 external=1",
                "layer type=java.lang.String handled=1 external=0"), report);
        coverage.finish(entry -> fail("Previous world leaked"));
    }

    @Test void disabledIsSilent() {
        var coverage = new DrawCoverage(false);
        coverage.particles.route(Object.class, false);
        coverage.finish(entry -> fail("Disabled coverage produced a report"));
    }
}
