package com.haikalat.host.renderer.terrain;

import com.haikalat.host.renderer.api.input.SectionInput.Change;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static com.haikalat.host.renderer.api.input.SectionInput.Change.*;
import static org.junit.jupiter.api.Assertions.*;

class SectionChangesTest {
    @Test void orderedChangesRetainReplacementsAndPriorityAcrossGrowthAndReuse() {
        var deltas = new SectionChanges();
        deltas.add(UNLOAD, -4, 0, 7);
        deltas.add(LOAD, -4, 0, 7);
        deltas.add(DIRTY, -4, -2, 7);
        deltas.add(DIRTY, -4, -2, 7);
        deltas.add(URGENT, -4, -2, 7);
        deltas.add(VISIBILITY, 0, 0, 0);
        for (int i = 0; i < 1024; i++) deltas.add(LIGHT, i, -10, -i);
        deltas.add(VISIBILITY, 0, 0, 0);
        assertTrue(deltas.removed(-4, 7));
        assertFalse(deltas.removed(7, -4));
        var order = new ArrayList<Change>();
        deltas.drain((kind, x, y, z) -> {
            if (kind == LIGHT) {
                assertEquals(order.size() - 4, x);
                assertEquals(-10, y);
                assertEquals(-x, z);
            }
            order.add(kind);
        });
        assertEquals(List.of(UNLOAD, LOAD, DIRTY, URGENT), order.subList(0, 4));
        assertEquals(VISIBILITY, order.getLast());
        assertEquals(1029, order.size());
        assertFalse(deltas.pending());
        assertFalse(deltas.removed(-4, 7));
        deltas.drain((kind, x, y, z) -> fail("Replayed a delta"));
    }
}
