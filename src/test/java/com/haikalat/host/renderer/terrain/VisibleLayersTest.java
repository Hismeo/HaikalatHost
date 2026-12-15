package com.haikalat.host.renderer.terrain;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class VisibleLayersTest {
    private record Mesh(int mask) {}
    private static final class Section {
        Mesh mesh;
        Section(int mask) { mesh = new Mesh(mask); }
    }

    private static VisibleLayers<Section, Mesh> plan(int capacity) {
        return new VisibleLayers<>(capacity, s -> s.mesh, (s, m) -> m.mask);
    }

    @Test
    void fullCommandBufferAndBufferedExternalDrawResumeAtTheExactRowInBothDirections() {
        int limit = 4096;
        for (boolean reverse : new boolean[]{false, true}) {
            var plan = plan(limit * 4);
            var list = new ObjectArrayList<Section>();
            int length = limit * 2 + 9;
            for (int i = 0; i < length; i++) list.add(new Section(0));
            for (int i = 0; i < limit; i++) {
                int step = 2 * i + 1;
                list.get(reverse ? length - step - 1 : step).mesh = new Mesh(1);
            }
            int start = reverse ? length : 0;
            int end = length - start;
            int row = reverse ? length - limit * 2 : limit * 2;
            var cursor = list.listIterator(start);
            assertTrue(plan.capture(cursor, reverse));
            plan.resume(cursor, 0, row, reverse, false, true);
            assertEquals(end, cursor.nextIndex(), "Only empty sections follow this full batch");

            list.get(reverse ? 1 : length - 2).mesh = new Mesh(1);
            cursor = list.listIterator(start);
            assertTrue(plan.capture(cursor, reverse));
            plan.resume(cursor, 0, row, reverse, false, true);
            assertEquals(row, cursor.nextIndex());
            for (int i = row; i != end; i += reverse ? -1 : 1) {
                assertSame(list.get(reverse ? i - 1 : i), reverse ? cursor.previous() : cursor.next());
            }
            int afterBuffered = reverse ? start - 2 : start + 2;
            cursor = list.listIterator(start);
            assertTrue(plan.capture(cursor, reverse));
            plan.resume(cursor, 0, afterBuffered, reverse, true, false);
            assertEquals(afterBuffered, cursor.nextIndex());
            assertSame(list.get(reverse ? start - 3 : 2), reverse ? cursor.previous() : cursor.next());

            while (list.size() <= limit * 4) list.add(new Section(1));
            start = reverse ? list.size() : 0;
            cursor = list.listIterator(start);
            assertFalse(plan.capture(cursor, reverse));
            assertEquals(start, cursor.nextIndex());
        }
    }

    @Test
    void projectedRunUsesItsCommandCapacityWithoutKeepingAnotherMeshList() {
        var run = ResidentRun.<Object>projected(4096);
        assertFalse(run.append(new Object(), new Object()));
        var tail = new Object();
        run.origin(4095, 16, 32, 48);
        run.publish(17, 0, 0, 0, 4096, tail, 16, 32, 48);
        assertTrue(run.eligible(17, 0, 0, 0));
        assertFalse(run.geometryEligible(18));
        assertEquals(4096, run.draws());
        assertSame(tail, run.tail());
        assertThrows(IllegalArgumentException.class, () -> run.publish(17, 0, 0, 0, 4097, tail, 0, 0, 0));
        run.reset();
        assertNull(run.tail());
        assertFalse(run.geometryEligible(17));
    }

    @Test
    void sameMaskReplacementChangesOnlyAffectedVersionsEvenWithTheSameValue() {
        var plan = plan(4);
        var front = new Section(1);
        var water = new Section(8);
        var air = new Section(0);
        var order = ObjectArrayList.of(front, water, air);
        assertTrue(plan.capture(order.listIterator(), false));
        long solid = plan.version(0), sorted = plan.version(3);
        assertTrue(plan.empty(VisibleLayers.TRIPWIRE));
        water.mesh = new Mesh(8);
        air.mesh = new Mesh(16);
        assertTrue(plan.capture(order.listIterator(3), true));
        assertEquals(solid, plan.version(0));
        assertNotEquals(sorted, plan.version(3));
        assertEquals(2, plan.next(VisibleLayers.TRIPWIRE, 0, false));
        assertSame(water.mesh, plan.mesh(1));
        order.remove(2);
        assertTrue(plan.capture(order.listIterator(), false));
        assertTrue(plan.empty(VisibleLayers.TRIPWIRE));
        assertNull(plan.section(2));
        assertNull(plan.mesh(2));
        assertEquals(solid, plan.version(0));
        var replacement = new Section(0);
        replacement.mesh = front.mesh;
        order.set(0, replacement);
        assertTrue(plan.capture(order.listIterator(), false));
        assertNotEquals(solid, plan.version(0));
        order.clear();
        assertTrue(plan.capture(order.listIterator(), true));
        assertTrue(plan.empty(0));
        assertTrue(plan.empty(3));
        assertNull(plan.mesh(0));
    }

    @Test
    void unknownInputAndCapacityMissLeaveTheEntireOriginalOrderAvailable() {
        for (boolean reverse : new boolean[]{false, true}) {
            var plan = plan(3);
            var order = ObjectArrayList.of(new Section(1), new Section(8), new Section(7));
            assertTrue(plan.capture(order.listIterator(), false));
            int start = reverse ? 3 : 0;
            for (Mesh unknown : new Mesh[]{null, new Mesh(-1), new Mesh(32)}) {
                var cursor = order.listIterator(start);
                order.get(reverse ? 0 : 2).mesh = unknown;
                assertFalse(plan.capture(cursor, reverse));
                assertEquals(start, cursor.nextIndex());
                assertSame(reverse ? order.get(2) : order.get(0), reverse ? cursor.previous() : cursor.next());
                assertEquals(0, plan.size());
                assertTrue(plan.empty(0));
            }
            order.get(reverse ? 0 : 2).mesh = new Mesh(3);
            order.add(new Section(2));
            var cursor = order.listIterator(reverse ? order.size() : 0);
            assertFalse(plan.capture(cursor, reverse));
            assertEquals(reverse ? order.size() : 0, cursor.nextIndex());
            var partial = order.listIterator(1);
            assertFalse(plan.capture(partial, reverse));
            assertEquals(1, partial.nextIndex());
        }
    }

    @Test
    void failureWhileReadingAChangedRowDoesNotPublishAPartialPlan() {
        var plan = new VisibleLayers<Section, Mesh>(2, s -> s.mesh, (s, m) -> {
            if (m.mask == 8) throw new IllegalStateException();
            return m.mask;
        });
        var order = ObjectArrayList.of(new Section(1), new Section(8));
        var cursor = order.listIterator();
        assertThrows(IllegalStateException.class, () -> plan.capture(cursor, false));
        assertEquals(0, cursor.nextIndex());
        assertEquals(0, plan.size());
        assertTrue(plan.empty(0));
        assertNull(plan.mesh(0));
        order.get(1).mesh = new Mesh(2);
        assertTrue(plan.capture(cursor, false));
        assertFalse(plan.empty(0));
    }

    @Test
    void projectionsFollowTheStockOrderAcrossInsertionsRebuildsAndDirectionChanges() {
        var random = new Random(3289);
        var plan = plan(257);
        var order = new ObjectArrayList<Section>();
        for (int i = 0; i < 257; i++) order.add(new Section(random.nextInt(32)));
        for (int frame = 0; frame < 500; frame++) {
            if (frame % 3 == 0) Collections.swap(order, random.nextInt(order.size()), random.nextInt(order.size()));
            if (frame % 5 == 0) order.remove(random.nextInt(order.size()));
            if (frame % 7 == 0) order.add(random.nextInt(order.size()), new Section(random.nextInt(32)));
            order.get(random.nextInt(order.size())).mesh = new Mesh(random.nextInt(32));
            boolean reverse = random.nextBoolean();
            var cursor = order.listIterator(reverse ? order.size() : 0);
            assertTrue(plan.capture(cursor, reverse));
            assertEquals(reverse ? 0 : order.size(), cursor.nextIndex());
            assertEquals(order.size(), plan.size());
            for (int layer = 0; layer <= VisibleLayers.TRIPWIRE; layer++) {
                var expected = new ArrayList<Section>();
                for (Section section : order) if ((section.mesh.mask & 1 << layer) != 0) expected.add(section);
                boolean back = layer == 3;
                if (back) Collections.reverse(expected);
                var actual = new ArrayList<Section>();
                int start = back ? order.size() - 1 : 0;
                for (int i = plan.next(layer, start, back); i >= 0; i = plan.next(layer, i + (back ? -1 : 1), back)) {
                    actual.add(plan.section(i));
                    assertSame(order.get(i).mesh, plan.mesh(i));
                }
                assertEquals(expected, actual);
            }
        }
    }
}
