package com.haikalat.host.renderer.terrain;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static com.haikalat.host.renderer.terrain.SolidFrustumCulling.Dispatch.*;

class OrderedTerrainTest {
    @Test
    void onlyProvenEmptyInputsCanChangeWithoutRebuildingTheLayer() {
        for (boolean reverse : new boolean[]{false, true}) {
            var draw = new AtomicReference<>("draw");
            var air = new AtomicReference<>("uncompiled");
            var sections = new ObjectArrayList<AtomicReference<String>>();
            sections.add(reverse ? air : draw);
            sections.add(reverse ? draw : air);
            int start = reverse ? 2 : 0;
            var run = new ResidentRun<Object>(2);
            run.append(draw, draw.get());
            run.append(air, air.get());
            run.markEmpty();
            run.publish(11, 0, 0, 0, 1, draw, 0, 0, 0);
            air.set("empty");
            var iterator = sections.listIterator(start);
            assertTrue(run.consumeIfCurrent(iterator, reverse, AtomicReference::get, "empty"::equals));
            assertEquals(2 - start, iterator.nextIndex());
            assertTrue(run.consumeIfCurrent(sections.listIterator(start), reverse, AtomicReference::get));
            assertSame(draw, run.tail());
            air.set("tripwire");
            iterator = sections.listIterator(start);
            assertFalse(run.consumeIfCurrent(iterator, reverse, AtomicReference::get, "empty"::equals));
            assertEquals(start, iterator.nextIndex());
            air.set("empty");
            draw.set("empty");
            assertFalse(run.consumeIfCurrent(sections.listIterator(start), reverse, AtomicReference::get, "empty"::equals));

            // The previously empty input now occupies the last draw position of a fresh run.
            air.set("draw");
            run.reset();
            run.append(draw, draw.get());
            run.markEmpty();
            run.append(air, air.get());
            run.publish(12, 1, 0, 0, 1, air, 0, 0, 0);
            air.set("empty");
            assertFalse(run.consumeIfCurrent(sections.listIterator(start), reverse, AtomicReference::get, "empty"::equals));
        }
    }

    @Test
    void readsEveryPublishedMeshAndRewindsOnMutationInEitherDirection() {
        var sections = new ObjectArrayList<AtomicReference<Object>>();
        for (int i = 0; i < 3; i++) sections.add(new AtomicReference<>(new Object()));
        for (boolean reverse : new boolean[]{false, true}) {
            var run = new ResidentRun<Object>(3);
            for (int i = 0; i < 3; i++) {
                int j = reverse ? 2 - i : i;
                assertTrue(run.append(sections.get(j), sections.get(j).get()));
            }
            int start = reverse ? 3 : 0;
            var input = sections.listIterator(start);
            assertFalse(run.consumeIfCurrent(input, reverse, AtomicReference::get)); // not submitted
            run.publish(3, 0, 0, 0, 2, sections.get(reverse ? 0 : 2), 0, 0, 0);
            assertTrue(run.consumeIfCurrent(input, reverse, AtomicReference::get));
            assertEquals(reverse ? 0 : 3, input.nextIndex());
            for (int i = 0; i < 3; i++) {
                var old = sections.get(i).getAndSet(new Object());
                input = sections.listIterator(start);
                assertFalse(run.consumeIfCurrent(input, reverse, AtomicReference::get));
                assertEquals(start, input.nextIndex());
                sections.get(i).set(old);
                var replaced = sections.set(i, new AtomicReference<>(old));
                assertFalse(run.consumeIfCurrent(input, reverse, AtomicReference::get));
                assertEquals(start, input.nextIndex());
                sections.set(i, replaced);
            }
            for (int size : new int[]{0, 2, 4}) {
                var changed = sections.clone();
                if (size == 4) changed.add(reverse ? 0 : 3, new AtomicReference<>(new Object()));
                else if (reverse) changed.removeElements(0, 3 - size);
                else changed.size(size);
                input = changed.listIterator(reverse ? size : 0);
                assertFalse(run.consumeIfCurrent(input, reverse, AtomicReference::get));
                assertEquals(reverse ? size : 0, input.nextIndex());
            }
            run.reset();
            assertFalse(run.consumeIfCurrent(sections.listIterator(start), reverse, AtomicReference::get));
        }
    }

    @Test
    void cameraMotionOnlyChangesOffsetsAndNeverAccumulatesFloatRounding() {
        var run = new ResidentRun<String>(3);
        var commands = ByteBuffer.allocate(40).order(ByteOrder.nativeOrder());
        var offsets = ByteBuffer.allocate(24).order(ByteOrder.nativeOrder());
        var batch = new SolidDrawBatch(2, commands, offsets, false);
        int[][] positions = {{29_999_872, 160, -29_999_888}, {29_999_856, -32, -29_999_920}};
        run.append("front", "first");
        run.append("empty", "air");
        run.append("back", "second");
        for (int i = 0; i < 2; i++) {
            int[] p = positions[i];
            run.origin(i, p[0], p[1], p[2]);
            batch.appendIndexed(6, 6 * i, 4 * i, p[0], p[1], p[2], 0, 0, 0);
        }
        run.publish(3, 0, 0, 0, 2, "second", batch.x(1), batch.y(1), batch.z(1));
        batch.commandsForUpload();
        batch.offsetsForUpload();
        byte[] original = commands.array().clone();
        for (int j = 0; j < 257; j++) {
            double x = 29_999_893.0 + j * 0.00021, y = 63.3 - j * 0.1, z = -29_999_869.0 - j * 0.00012;
            assertTrue(run.geometryEligible(3));
            assertFalse(run.sameCamera(x, y, z));
            run.writeOffsets(batch, x, y, z);
            assertEquals(24, batch.offsetsForUpload().remaining());
            for (int i = 0; i < 2; i++) {
                assertEquals((float) (positions[i][0] - x), batch.x(i));
                assertEquals((float) (positions[i][1] - y), batch.y(i));
                assertEquals((float) (positions[i][2] - z), batch.z(i));
                assertEquals(batch.z(i), offsets.getFloat(12 * i + 8));
            }
            run.publish(3, x, y, z, 2, run.tail(), batch.x(1), batch.y(1), batch.z(1));
            assertTrue(run.eligible(3, x, y, z));
            assertEquals(batch.z(1), run.z());
        }
        assertArrayEquals(original, commands.array());
        assertEquals(0, commands.position());
        assertFalse(run.geometryEligible(4));
        assertFalse(run.matches(1, "empty", "new mesh"));
    }

    @Test
    void onlySubmittedVisibilityCanBeReplayedAndInvalidDepthRestoresEverySlot() {
        var solid = new SolidFrustumCulling.Layer();
        var cutout = new SolidFrustumCulling.Layer();
        var view = new Matrix4f();
        assertEquals(CULL, solid.plan(false, true, view));
        assertEquals(CULL, solid.plan(true, true, view));
        solid.submitted(false, CULL, view);
        assertEquals(NONE, solid.plan(true, true, new Matrix4f(view)));
        assertEquals(CULL, cutout.plan(true, true, view));
        assertEquals(CULL, solid.plan(false, true, view));
        view.rotateY(0.01f);
        assertEquals(CULL, solid.plan(true, true, view));
        solid.submitted(true, CULL, view);
        assertEquals(SHOW_ALL, solid.plan(true, false, view));
        assertEquals(NONE, solid.plan(false, false, view));
        solid.submitted(true, SHOW_ALL, view);
        assertEquals(NONE, solid.plan(true, false, view));
        assertEquals(CULL, solid.plan(true, true, view));
        solid.submitted(true, CULL, view);
        solid.submitted(false, NONE, view);
        assertEquals(CULL, solid.plan(true, true, view));
    }

    @Test
    void replayNeedsIdenticalOrderPublishedMeshCameraAndBackingEpoch() {
        var run = new ResidentRun<String>(2);
        Object section = new Object(), empty = new Object(), emptyMesh = new Object();
        String mesh = new String("mesh");
        assertTrue(run.append(section, mesh));
        assertTrue(run.append(empty, emptyMesh));
        assertFalse(run.eligible(12, 1, 2, 3));
        run.publish(12, 1, 2, 3, 1, "last", -16, 0, 32);
        assertTrue(run.eligible(12, 1, 2, 3));
        assertFalse(run.eligible(13, 1, 2, 3)); // includes an in-place transparent index change
        assertFalse(run.eligible(12, 1, 2, Math.nextUp(3.0)));
        assertEquals(2, run.size());
        assertTrue(run.matches(0, section, mesh));
        assertFalse(run.matches(0, section, new String("mesh")));
        assertFalse(run.matches(0, empty, emptyMesh));
        assertFalse(run.matches(1, empty, mesh));
        assertFalse(run.matches(2, section, mesh));
        assertEquals("last", run.tail());
        assertEquals(1, run.draws());
        assertEquals(-16, run.x());
        assertEquals(32, run.z());
        run.reset();
        assertFalse(run.eligible(12, 1, 2, 3));
        assertNull(run.tail());
        assertThrows(IllegalArgumentException.class, () -> run.publish(12, 1, 2, 3, 1, "last", 0, 0, 0));
        assertTrue(run.append(section, mesh));
        assertTrue(run.append(empty, emptyMesh));
        assertFalse(run.append(section, mesh));
    }

    @Test
    void rollbackKeepsTheSubmittedPrefixAndRestoresTheExactVanillaSuffixInEitherDirection() {
        var sections = ObjectArrayList.of(1, 2, 3, 4, 5);
        for (int start = 0; start <= sections.size(); start++) {
            for (int current = 0; current <= sections.size(); current++) {
                var iterator = sections.listIterator(current);
                ResidentRun.rewind(iterator, start);
                assertEquals(start, iterator.nextIndex());
                if (iterator.hasNext()) assertEquals(sections.get(start), iterator.next());
            }
        }
    }

    @Test
    void largeUnsignedIndicesStayInsideTheSectionAndPreserveTheSourceWindow() {
        int vertexCount = 40_000;
        var source = ByteBuffer.allocate(16 + vertexCount / 4 * 6 * Short.BYTES).order(ByteOrder.nativeOrder());
        source.position(16);
        source.putShort(16, (short) (vertexCount - 1));
        int limit = source.limit();
        assertTrue(TerrainGeometry.validIndices(source, vertexCount));
        ByteOrder other = ByteOrder.nativeOrder() == ByteOrder.BIG_ENDIAN ? ByteOrder.LITTLE_ENDIAN : ByteOrder.BIG_ENDIAN;
        assertFalse(TerrainGeometry.validIndices(source.duplicate().order(other), vertexCount));
        assertEquals(16, source.position());
        assertEquals(limit, source.limit());
        source.putShort(16, (short) vertexCount);
        assertFalse(TerrainGeometry.validIndices(source, vertexCount));
        source.putShort(16, (short) 0);
        assertFalse(TerrainGeometry.validIndices(source.limit(limit - 1), vertexCount));
        assertFalse(TerrainGeometry.validIndices(source, 0));
        assertFalse(TerrainGeometry.validIndices(null, 4));
    }

    @Test
    void sortedCommandsKeepCallerOrderAndIndexOffsetsAreInElements() {
        var draws = new SolidDrawBatch(2, ByteBuffer.allocate(40), ByteBuffer.allocate(32), false);
        draws.reset();
        draws.appendIndexed(24, 1278, 9012, -32, 16, 48, 1.25, 63.5, -5);
        draws.appendIndexed(12, 6, 0, 0, 32, -48, 1.25, 63.5, -5);
        var commands = draws.commandsForUpload().asIntBuffer();
        var output = new int[commands.remaining()];
        commands.get(output);
        assertArrayEquals(new int[]{24, 1, 1278, 9012, 0, 12, 1, 6, 0, 1}, output);
        assertEquals(-33.25f, draws.x(0));
        assertEquals(-43f, draws.z(1));
        draws.reset();
        draws.append(6, 101, 32, 64, -48, 0, 0, 0);
        var reset = draws.commandsForUpload();
        assertEquals(0, reset.getInt(8));
        assertEquals(0, reset.getInt(16));
    }

    @Test
    void unknownModesNeverInstallAnExperimentalPath() {
        assertEquals(TerrainMode.VANILLA, TerrainMode.parse("all"));
        assertFalse(TerrainMode.parse("opaque").translucent());
        assertTrue(TerrainMode.parse("ordered").translucent());
        assertTrue(TerrainMode.parse("ordered").cutouts());
        assertFalse(TerrainMode.parse("ordered").cull());
        assertTrue(TerrainMode.parse("solid-cull").cull());
        assertTrue(TerrainMode.parse("ordered-cull").cull());
        assertTrue(TerrainMode.parse("ordered-cull").translucent());
        assertTrue(TerrainMode.parse("ordered-cull").cutouts());
    }
}
