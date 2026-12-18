package com.haikalat.host.renderer.entity;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class EntityOverlayTest {
    @Test void damageWinsAndWhiteUsesSixteenDiscreteColumns() {
        assertEquals(-1, Entities.overlay(true,.8f));
        assertEquals(0, Entities.overlay(false,0));
        assertEquals(0, Entities.overlay(false,Math.nextDown(1f/15)));
        assertEquals(13, Entities.overlay(false,1f/15));
        assertEquals(90, Entities.overlay(false,.5f));
        assertEquals(192, Entities.overlay(false,1));
        assertEquals(192, Entities.overlay(false,1.1f));
    }
}
