package com.haikalat.host.renderer.graph.pipeline;

import com.haikalat.host.renderer.api.interop.Target;
import com.haikalat.host.renderer.api.interop.Target.Slot;
import com.haikalat.host.renderer.api.interop.Targets;
import com.haikalat.host.renderer.resource.material.Style;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class OutlineRunsTest {
    private static final Target MAIN = new Target(1,2,3,16,16,1);
    private static final Target MASK = new Target(4,5,6,16,16,2);
    private record Pair(Target outline) implements Targets {
        public Target find(Slot slot) { return slot == Slot.MAIN ? MAIN : outline; }
        public boolean separateTransparency() { return false; }
        public boolean outlines() { return true; }
    }

    @Test void preservesMaskOrderAndRejectsReadersAcrossAnyAlias() {
        var runs = new OutlineRuns();
        var pair = new Pair(MASK);
        for (int i = 0; i < 512; i++) {
            assertTrue(runs.defer(2*i+1,Style.OUTLINE,10+i,pair));
            assertTrue(runs.independent(Slot.MAIN,Style.MODEL,8,9));
        }
        assertFalse(runs.independent(Slot.MAIN,Style.MODEL,MASK.color(),9));
        assertFalse(runs.independent(Slot.MAIN,Style.MODEL,8,MASK.depth()));
        assertFalse(runs.independent(Slot.ITEMS,Style.MODEL,8,9));
        assertFalse(runs.independent(Slot.MAIN,Style.TRANSPARENT,8,9));
        assertFalse(runs.defer(1024,Style.OUTLINE,MAIN.depth(),pair));
        assertFalse(runs.defer(1024,Style.OUTLINE,MAIN.color(),pair));
        assertEquals(512,runs.size());
        for (int i = 0; i < runs.size(); i++) assertEquals(2*i+1,runs.block(i));
        runs.clear();
        assertEquals(0,runs.size());
        assertTrue(runs.defer(0,Style.OUTLINE,0,pair));
        assertEquals(0,runs.block(0));
    }

    @Test void rejectsAliasedTargetsAndNonMaskMaterials() {
        var runs = new OutlineRuns();
        for (Target target : new Target[] {MAIN, new Target(4,2,6,16,16,1),
                new Target(4,3,6,16,16,1), new Target(4,5,2,16,16,1), new Target(4,5,3,16,16,1)}) {
            assertFalse(runs.defer(1,Style.OUTLINE,0,new Pair(target)));
        }
        assertFalse(runs.defer(1,Style.MODEL,0,new Pair(MASK)));
        assertEquals(0,runs.size());
    }
}
