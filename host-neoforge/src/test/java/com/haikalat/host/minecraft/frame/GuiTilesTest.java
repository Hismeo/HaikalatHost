package com.haikalat.host.minecraft.frame;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class GuiTilesTest {
    private record Rect(int x, int y, int w, int h) {}

    @Test void partialRightAndBottomCellsKeepVanillaOrderAndExtent() {
        var tiles = new ArrayList<Rect>();
        GuiTiles.visit(9, 7, 4, 5, (x,y,w,h) -> tiles.add(new Rect(x,y,w,h)));
        assertEquals(List.of(new Rect(0,0,4,5), new Rect(0,5,4,2), new Rect(4,0,4,5),
                new Rect(4,5,4,2), new Rect(8,0,1,5), new Rect(8,5,1,2)), tiles);
    }

    @Test void oneStretchOrOutOfRangeInputKeepsNativeSemantics() {
        assertFalse(GuiTiles.eligible(10, 10, 10, 10));
        assertFalse(GuiTiles.eligible(10, 10, 0, 10));
        assertFalse(GuiTiles.eligible(0, 10, 10, 10));
        assertFalse(GuiTiles.eligible(Integer.MAX_VALUE, Integer.MAX_VALUE, 1, 1));
        assertTrue(GuiTiles.eligible(32, 32, 1, 1));
        assertFalse(GuiTiles.eligible(33, 32, 1, 1));
    }

    @Test void buttonCenterAndFourEdgesUseFiveBatchesForTwentyFourTiles() {
        int[][] spans = {{274,3,194,3}, {274,3,194,3}, {3,57,3,14}, {3,57,3,14}, {274,57,194,14}};
        int[] count = new int[2];
        for (var s : spans) {
            assertTrue(GuiTiles.eligible(s[0], s[1], s[2], s[3]));
            GuiTiles.visit(s[0], s[1], s[2], s[3], (x,y,w,h) -> {
                count[0]++;
                count[1] += w * h;
            });
        }
        assertEquals(24, count[0]);
        assertEquals(280 * 63 - 4 * 3 * 3, count[1]);
    }
}
