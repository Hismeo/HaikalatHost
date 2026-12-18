package com.haikalat.host.renderer.graph.pipeline;

import com.haikalat.host.renderer.resource.material.Style;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MaterialRunsTest {
    @Test void hurtAndFlashKeepTheirOwnUniformWithTheSameSkinAndShader() {
        var runs = new MaterialRuns();
        assertTrue(runs.add(0,Style.MODEL,-1,0));
        assertTrue(runs.add(1,Style.MODEL,-1,-1));
        assertTrue(runs.add(2,Style.MODEL,-1,178));
        assertTrue(runs.add(3,Style.MODEL,-1,179));
        assertTrue(runs.add(4,Style.MODEL,-1,178));
        assertEquals(4,runs.size());
        assertEquals(4,runs.next(runs.first(2)));
        assertEquals(-1,runs.next(runs.first(0)));
        assertEquals(-1,runs.next(runs.first(1)));
        assertFalse(runs.add(5,Style.DECAL,3,-1));
    }

    @Test void combineOnlyOpaquePartsAndPreserveChainsAndShadowOrder() {
        var runs = new MaterialRuns();
        for (int i = 0; i < 200; i++) {
            assertTrue(runs.add(i * 3, Style.MODEL, 5, 0));
            assertTrue(runs.add(i * 3 + 1, Style.SOLID, 5, 0));
            assertTrue(runs.add(i * 3 + 2, Style.DECAL, 8, 0));
        }
        assertEquals(3, runs.size());
        for (int i = 0; i < 3; i++) {
            int next = runs.first(i);
            for (int j = i; j < 600; j += 3) {
                assertEquals(j, next);
                next = runs.next(next);
            }
            assertEquals(-1, next);
        }
        assertFalse(runs.add(600, Style.DECAL, 9, 0));
        assertFalse(runs.add(600, Style.TRANSPARENT, 5, 0));
        assertFalse(runs.add(600, Style.GLINT, 5, 0));
        assertFalse(runs.add(600, Style.ITEM, 5, 0));
        runs.clear();
        assertEquals(0, runs.size());
        for (int i = 0; i < 512; i++) assertTrue(runs.add(i, Style.MODEL, i, 0));
        assertEquals(512, runs.size());
        for (int i = 0; i < 512; i++) {
            assertEquals(i, runs.first(i));
            assertEquals(-1, runs.next(i));
        }
    }
}
