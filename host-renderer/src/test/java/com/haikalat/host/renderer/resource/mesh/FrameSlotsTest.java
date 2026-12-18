package com.haikalat.host.renderer.resource.mesh;

import com.haikalat.host.renderer.diagnostics.FrameTrace;
import com.haikalat.host.renderer.diagnostics.StreamStats;
import com.kaleblangley.haikalat.gpu.sync.SlotCompletionTracker;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FrameSlotsTest {
    private final StreamStats stats = new StreamStats();
    private final FrameTrace trace = new FrameTrace(8);
    private final List<Integer> released = new ArrayList<>();
    private final List<Integer> polls = new ArrayList<>();
    private int issued;
    private boolean slow, stuck, failInsert;

    private FrameSlots<Integer> slots() {
        return slots(false);
    }

    private FrameSlots<Integer> slots(boolean ahead) {
        var tracker = new SlotCompletionTracker<Integer>(ahead ? 3 : 2, () -> {
            if (failInsert) throw new IllegalStateException("lost sync");
            return ++issued;
        }, (id,nanos) -> {
            polls.add(id);
            return !stuck && (!slow || nanos > 0);
        }, released::add);
        return new FrameSlots<>(190, tracker, stats, trace, ahead);
    }

    @Test void aBusySlotCanBorrowOnlyItsDisjointTailAndThenItsReleasedPrefix() {
        slow = true;
        try (var ring = slots(true)) {
            ring.begin(); assertEquals(0,ring.allocate(45)); ring.end();
            ring.begin(); assertEquals(256,ring.allocate(51)); ring.end();
            ring.begin();
            assertEquals(64,ring.allocate(30));
            assertEquals(128,ring.allocate(10));
            ring.end();
            assertEquals(0,stats.waits);
            assertTrue(released.isEmpty());
            ring.begin(); assertEquals(320,ring.allocate(25)); ring.end();
            assertEquals(List.of(1), released);
            ring.begin();
            assertEquals(0,ring.allocate(63));
            assertEquals(-1,ring.allocate(1)); // next aligned byte belongs to frame 3
            ring.end();
            assertEquals(List.of(1,2),released);
            assertEquals(3,stats.shared);
            assertEquals(3,stats.pendingPeak);
            assertEquals(1,stats.spills);
            slow = false;
        }
        assertEquals(5,stats.completed);
        assertEquals(java.util.Set.of(1,2,3,4,5),java.util.Set.copyOf(released));
    }

    @Test void noRoomInTheOtherHalfRequiresTheLatestFenceEvenInLookaheadMode() {
        try (var ring = slots(true)) {
            ring.begin(); ring.allocate(65); ring.end();
            ring.begin(); ring.end();
            stuck = true;
            ring.begin();
            assertThrows(IllegalStateException.class,() -> ring.allocate(63));
            assertEquals(0,stats.shared);
            assertEquals(0,stats.completed);
            assertEquals(1,stats.timeouts);
            ring.end();
            stuck = false;
        }
        assertEquals(1,stats.completed);
    }

    @Test void arbitraryBatchSizesCannotOverlapThePreviousThreeFences() {
        var random = new java.util.Random(440201);
        for (boolean ahead : new boolean[]{false,true}) {
            int capacity = 512;
            int[] owner = new int[capacity];
            var counts = new StreamStats();
            var tracker = new SlotCompletionTracker<Integer>(ahead ? 3 : 2, () -> (int)counts.issued + 1,
                    (id,timeout) -> timeout > 0 || random.nextInt(6)==0, id -> {
                        for (int i=0;i<owner.length;i++) if (owner[i]==id) owner[i]=0;
                    });
            try (var ring = new FrameSlots<>(190,tracker,counts,trace,ahead)) {
                for (int frame=0;frame<4096;frame++) {
                    ring.begin();
                    int batches = random.nextInt(6);
                    for (int j=0;j<batches;j++) {
                        int bytes=random.nextInt(1,210);
                        int offset=(int)ring.allocate(bytes);
                        if (offset<0) continue;
                        assertEquals(0,offset%64);
                        assertEquals(frame%2,offset/256);
                        assertTrue(offset%256+bytes<=190);
                        for (int i=offset;i<offset+bytes;i++) {
                            if (owner[i]!=0) fail("Unretired byte "+i+" from fence "+owner[i]);
                            owner[i]=(int)counts.issued+1;
                        }
                    }
                    ring.end();
                    assertTrue(counts.issued-counts.completed<=(ahead?3:2));
                }
            }
            assertArrayEquals(new int[capacity],owner);
            assertEquals(counts.issued,counts.completed);
            assertEquals(ahead,counts.shared > 0);
        }
    }

    @Test void rangesAreDisjointWithinAndAcrossFrames() {
        try (var ring = slots()) {
            assertEquals(512,ring.capacity());
            assertThrows(IllegalStateException.class, () -> ring.allocate(4));
            ring.begin();
            assertThrows(IllegalStateException.class,ring::begin);
            assertEquals(0,ring.allocate(49));
            assertEquals(64,ring.allocate(62));
            assertEquals(-1,ring.allocate(63));
            assertEquals(128,ring.allocate(62));
            ring.end();
            assertEquals(1,issued);
            ring.begin();
            assertEquals(256,ring.allocate(190));
            assertEquals(-1,ring.allocate(1));
            assertTrue(polls.isEmpty());
            ring.end();
            ring.begin();
            assertEquals(0,ring.allocate(1));
            assertEquals(List.of(1), released);
            ring.end();
        }
        assertEquals(3, stats.issued);
        assertEquals(stats.issued, stats.completed);
        assertEquals(2, stats.slotA);
        assertEquals(1, stats.slotB);
        assertEquals(5, stats.writes);
        assertEquals(190, stats.peak);
        assertEquals(2, stats.spills);
        assertEquals(64, stats.spillBytes);
        assertEquals(0, stats.waits);
    }

    @Test void slowGpuIsOnlyWaitedForBeforeTheFirstWriteToTheOldSlot() {
        try (var ring = slots()) {
            for (int frame = 1; frame <= 2; frame++) {
                trace.begin(frame);
                ring.begin();
                ring.allocate(4);
                ring.end();
            }
            slow = true;
            trace.begin(3);
            ring.begin();
            assertEquals(-1,ring.allocate(300));
            assertTrue(polls.isEmpty());
            assertEquals(0,ring.allocate(4));
            assertEquals(64,ring.allocate(10));
            assertEquals(List.of(1,1),polls);
            assertEquals(1,stats.waits);
            slow = false;
            ring.end();
        }
        assertEquals(3,released.size());
        assertTrue(trace.report().contains("FRAME 3 slot=A waitNs="));
        assertTrue(trace.report().contains("FRAME 3 slot=A completed=1"));
    }

    @Test void timeoutLeavesTheOldFenceInPlaceAndCannotExposeThatRange() {
        try (var ring = slots()) {
            ring.begin(); ring.allocate(32); ring.end();
            ring.begin(); ring.end();
            stuck = true;
            ring.begin();
            assertThrows(IllegalStateException.class,() -> ring.allocate(4));
            assertTrue(released.isEmpty());
            ring.end();
            assertEquals(1,issued);
            assertEquals(1,stats.timeouts);
            stuck = false;
            ring.begin(); ring.end();
            ring.begin();
            assertEquals(0,ring.allocate(20));
            assertEquals(List.of(1),released);
        }
        assertEquals(2, stats.completed);
    }

    @Test void abortedFrameFencesItsAlreadySubmittedPrefix() {
        try (var ring = slots()) {
            assertThrows(IllegalArgumentException.class,() -> {
                ring.begin();
                try {
                    ring.allocate(100);
                    throw new IllegalArgumentException("listener failed");
                } finally {
                    ring.end();
                }
            });
            ring.begin(); ring.end();
            ring.begin(); ring.allocate(8);
            assertEquals(List.of(1),released);
        }
        assertEquals(2,issued);
        assertEquals(2,released.size());
    }

    @Test void failedFencePermanentlyPreventsRecycling() {
        try (var ring = slots()) {
            ring.begin();
            ring.allocate(16);
            failInsert = true;
            assertThrows(IllegalStateException.class,ring::end);
            failInsert = false;
            assertThrows(IllegalStateException.class,ring::begin);
        }
        assertTrue(released.isEmpty());
    }
}
