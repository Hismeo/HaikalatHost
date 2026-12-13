package com.haikalat.host.renderer.terrain;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.*;

class OrderedTerrainTest {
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
        assertArrayEquals(new int[]{24, 1, 1278, 9012, 0, 12, 1, 6, 0, 0}, output);
        assertEquals(-33.25f, draws.x(0));
        assertEquals(-43f, draws.z(1));
        draws.reset();
        draws.append(6, 101, 32, 64, -48, 0, 0, 0);
        assertEquals(0, draws.commandsForUpload().getInt(8));
    }

    @Test
    void unknownModesNeverInstallAnExperimentalPath() {
        assertEquals(TerrainMode.VANILLA, TerrainMode.parse("all"));
        assertFalse(TerrainMode.parse("opaque").translucent());
        assertTrue(TerrainMode.parse("ordered").translucent());
        assertTrue(TerrainMode.parse("ordered").cutouts());
        assertFalse(TerrainMode.parse("ordered").cull());
        assertTrue(TerrainMode.parse("solid-cull").cull());
    }
}
