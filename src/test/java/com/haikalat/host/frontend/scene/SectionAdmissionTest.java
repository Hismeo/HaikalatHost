package com.haikalat.host.frontend.scene;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class SectionAdmissionTest {
    @Test
    void playerEditsAndExternalEntriesRemainOrderedAndDoNotHaveToWait() {
        var policy = new SectionAdmission(2);
        var list = new ArrayList<>(List.of(0, 1, 2, -1, 3, -2));
        policy.select(list, 0, 0, entry -> entry < 0 ? SectionAdmission.EXEMPT : entry);
        assertEquals(List.of(0, 1, -1, -2), list);
        assertTrue(policy.hasDeferred());
        list = new ArrayList<>(List.of(2, 3));
        policy.select(list, 0, 0, entry -> entry);
        assertEquals(List.of(2, 3), list);
        assertFalse(policy.hasDeferred());
    }

    @Test
    void hotPrefixCannotStarveAStableVisibleSetEvenUnderQueuePressure() {
        var policy = new SectionAdmission(12);
        var visible = IntStream.range(0, 35).boxed().toList();
        var seen = new HashSet<Integer>();
        for (int frame = 0; frame < visible.size(); frame++) {
            var list = new ArrayList<>(visible);
            policy.select(list, Integer.MAX_VALUE, Integer.MAX_VALUE, entry -> entry);
            assertEquals(1, list.size());
            assertTrue(policy.hasDeferred());
            assertTrue(seen.add(list.getFirst()));
        }
        assertEquals(new HashSet<>(visible), seen);
    }

    @Test
    void shrinkingOrReplacedListNeverWastesAnEntireWindow() {
        var policy = new SectionAdmission(4);
        var visible = IntStream.range(0, 19).boxed().toList();
        for (int i = 0; i < 4; i++) {
            policy.select(new ArrayList<>(visible), 0, 0, entry -> entry);
        }
        var pending = new ArrayList<>(List.of(7, 8, 9, 10, 11));
        var selected = new ArrayList<>(pending);
        policy.select(selected, 3, 2, entry -> entry);
        assertEquals(3, selected.size());
        pending.removeAll(selected);
        policy.select(pending, 0, 0, entry -> entry);
        assertEquals(2, pending.size());
        assertFalse(policy.hasDeferred());
        policy.select(new ArrayList<>(visible), 3, 3, entry -> entry);
        assertTrue(policy.hasDeferred());
        policy.select(new ArrayList<>(), 3, 3, entry -> 0);
        assertFalse(policy.hasDeferred());
    }

    @Test
    void favorsSharedRenderChunkSnapshotsButKeepsTheOriginalRelativeOrder() {
        long anchor = SectionAdmission.column(-1, -1);
        long adjacent = SectionAdmission.column(-1, 0);
        long diagonal = SectionAdmission.column(0, 0);
        long distant = SectionAdmission.column(8, 1);
        assertEquals(9, SectionAdmission.overlap(anchor, anchor));
        assertEquals(6, SectionAdmission.overlap(anchor, adjacent));
        assertEquals(4, SectionAdmission.overlap(anchor, diagonal));
        assertEquals(0, SectionAdmission.overlap(anchor, distant));
        var list = new ArrayList<>(List.of(anchor, distant, diagonal, adjacent, anchor, adjacent));
        var policy = new SectionAdmission(3);
        policy.select(list, 0, 0, column -> column);
        assertEquals(List.of(anchor, adjacent, anchor), list);
    }

    @Test
    void aLargeBacklogStillAdmitsAnEditBeyondTheLookaheadAndEventuallyDrains() {
        var policy = new SectionAdmission(7);
        var remaining = new ArrayList<>(IntStream.range(0, 753).boxed().toList());
        int frames = 0;
        do {
            var selected = new ArrayList<>(remaining);
            policy.select(selected, 0, 0, i -> i == 752 ? SectionAdmission.EXEMPT : SectionAdmission.column(i % 13, i % 6));
            if (frames == 0) assertEquals(752, selected.getLast());
            assertEquals(Math.min(remaining.size(), frames == 0 ? 8 : 7), selected.size());
            assertEquals(selected.stream().sorted().toList(), selected);
            remaining.removeAll(selected);
            frames++;
        } while (policy.hasDeferred());
        assertTrue(remaining.isEmpty());
        assertEquals(108, frames);
    }

    @Test
    void disabledOrOutOfRangeQuotasNeverBecomeActivePolicies() {
        assertThrows(IllegalArgumentException.class, () -> new SectionAdmission(0));
        assertThrows(IllegalArgumentException.class, () -> new SectionAdmission(129));
    }
}
