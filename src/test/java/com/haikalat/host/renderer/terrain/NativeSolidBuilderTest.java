package com.haikalat.host.renderer.terrain;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class NativeSolidBuilderTest {
    private static final NativeSolidBuilder.Material MATERIAL =
            new NativeSolidBuilder.Material(0xff918679, 0x00f000a0, .125f, .25f, .1875f, .3125f);
    private final NativeSolidBuilder writer = new NativeSolidBuilder();

    @Test
    void snapshotOwnsInputAndDrawBatchConsumesExactSequentialRange() {
        short[] center = new short[256], planes = new short[96];
        center[0] = 1;
        var snap = new NativeSolidBuilder.Snapshot(center, planes, MATERIAL);
        center[0] = 0;
        planes[0] = 1;
        writer.build(snap, true);
        assertEquals(6, writer.quads());
        assertEquals(new TerrainGeometry.Bounds(0, 0, 0, 1, 1, 1), writer.bounds());
        ByteBuffer data = writer.vertices();
        assertTrue(data.isReadOnly() && data.isDirect());
        assertEquals(ByteOrder.LITTLE_ENDIAN, data.order());
        assertEquals(6 * 128, data.remaining());
        assertEquals(MATERIAL.abgr(), data.getInt(12));
        assertEquals(MATERIAL.u0(), data.getFloat(16));
        assertEquals(MATERIAL.v0(), data.getFloat(20));
        assertEquals(MATERIAL.light(), data.getInt(24));
        assertEquals(0x8100, data.getInt(28)); // DOWN
        int[] expected = {4, 8, 16, 32, 1, 2};
        for (int i = 0; i < 6; i++) assertEquals(expected[i], writer.faceMask(i));
        var batch = new SolidDrawBatch(1, ByteBuffer.allocate(20), ByteBuffer.allocate(12), false);
        batch.append(writer.indexCount(), 128, 16, 32, -16, 1, 2, 3);
        ByteBuffer cmd = batch.commandsForUpload();
        assertEquals(36, cmd.getInt(0));
        assertEquals(128, cmd.getInt(12));
        assertEquals(-19, batch.z(0));
    }

    @Test
    void allOccludedOrEmptyClearsBoundsAndNoStaleFaceCanBeRead() {
        short[] full = new short[256], planes = new short[96];
        Arrays.fill(full, (short) -1);
        writer.build(new NativeSolidBuilder.Snapshot(full, planes, MATERIAL), true);
        assertEquals(1536, writer.quads());
        Arrays.fill(planes, (short) -1);
        writer.build(new NativeSolidBuilder.Snapshot(full, planes, MATERIAL), true);
        assertEquals(0, writer.vertices().remaining());
        assertNull(writer.bounds());
        assertThrows(IllegalStateException.class, () -> writer.faceMask(0));
        writer.build(new NativeSolidBuilder.Snapshot(new short[256], planes, MATERIAL), true);
        assertEquals(0, writer.indexCount());
        for (int i = 0; i < 6; i++) assertEquals(0, writer.count(i));
        assertThrows(IllegalArgumentException.class, () -> new NativeSolidBuilder.Snapshot(full, new short[95], MATERIAL));
        assertThrows(IllegalArgumentException.class, () -> new NativeSolidBuilder.Snapshot(new short[257], planes, MATERIAL));
    }

    @Test
    void sixNeighborPlanesCanExposeJustOneQuadWithFlatBounds() {
        short[] full = new short[256], planes = new short[96];
        Arrays.fill(full, (short) -1);
        for (int side = 0; side < 6; side++) {
            Arrays.fill(planes, (short) -1);
            planes[side * 16 + 13] ^= 1 << 7;
            writer.build(new NativeSolidBuilder.Snapshot(full, planes, MATERIAL), true);
            assertEquals(1, writer.quads());
            assertEquals(1 << side, writer.faceMask(0));
            assertEquals(TerrainGeometry.Bounds.read(writer.vertices(), 4, 0), writer.bounds());
            assertEquals(side % 2 * 16f, switch (side / 2) {
                case 0 -> writer.bounds().minX();
                case 1 -> writer.bounds().minY();
                default -> writer.bounds().minZ();
            });
        }
    }

    @Test
    void checkerboardHitsWorstCaseAndLastIndexIsStillUnsignedShort() {
        short[] rows = new short[256];
        for (int i = 0; i < rows.length; i++) rows[i] = (short) (((i ^ (i >> 4)) & 1) == 0 ? 0x5555 : 0xaaaa);
        writer.build(new NativeSolidBuilder.Snapshot(rows, new short[96], MATERIAL), true);
        assertEquals(12288, writer.quads());
        assertEquals(73728, writer.indexCount());
        for (int side = 0; side < 6; side++) assertEquals(2048, writer.count(side));
        QuadFaces faces = QuadFaces.read(writer.vertices(), 4 * writer.quads());
        var indices = ByteBuffer.allocate(writer.indexCount() * 2).order(ByteOrder.LITTLE_ENDIAN);
        faces.write(indices, 0);
        assertEquals(49151, Short.toUnsignedInt(indices.getShort(indices.position() - 4)));
    }

    @Test
    void randomSectionsAgreeWithScalarNeighborLookupAndActualVertexBounds() {
        Random random = new Random(27);
        short[] center = new short[256], planes = new short[96];
        int[] order = {2, 3, 4, 5, 0, 1};
        for (int sample = 0; sample < 16; sample++) {
            for (int i = 0; i < center.length; i++) center[i] = (short) random.nextInt();
            for (int i = 0; i < planes.length; i++) planes[i] = (short) random.nextInt();
            writer.build(new NativeSolidBuilder.Snapshot(center, planes, MATERIAL), true);
            int q = 0;
            for (int z = 0; z < 16; z++) for (int y = 0; y < 16; y++) for (int x = 0; x < 16; x++) {
                if (!occupied(center, planes, x, y, z)) continue;
                for (int side : order) {
                    int d = side % 2 == 0 ? -1 : 1;
                    if (!occupied(center, planes, x + (side < 2 ? d : 0), y + (side / 2 == 1 ? d : 0),
                            z + (side >= 4 ? d : 0))) assertEquals(1 << side, writer.faceMask(q++));
                }
            }
            assertEquals(q, writer.quads());
            assertEquals(TerrainGeometry.Bounds.read(writer.vertices(), 4 * q, 0), writer.bounds());
        }
    }

    private static boolean occupied(short[] rows, short[] planes, int x, int y, int z) {
        if (x < 0 || x > 15) return (planes[(x < 0 ? 0 : 16) + y] & (1 << z)) != 0;
        if (y < 0 || y > 15) return (planes[(y < 0 ? 32 : 48) + z] & (1 << x)) != 0;
        if (z < 0 || z > 15) return (planes[(z < 0 ? 64 : 80) + y] & (1 << x)) != 0;
        return (rows[y * 16 + z] & (1 << x)) != 0;
    }
}
