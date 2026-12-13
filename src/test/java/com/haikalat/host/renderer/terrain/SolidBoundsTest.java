package com.haikalat.host.renderer.terrain;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class SolidBoundsTest {
    @Test
    void includesModelOverhangAndRejectsInvalidPositionsWithoutMovingTheBuffer() {
        int dataStart = 4;
        int positionOffset = 4;
        var buffer = ByteBuffer.allocate(dataStart + 4 * TerrainGeometry.STRIDE).order(ByteOrder.nativeOrder());
        buffer.position(dataStart);
        position(buffer, 0, positionOffset, -3.2F, 1, 6);
        position(buffer, 1, positionOffset, 19.5F, 1, 4);
        position(buffer, 2, positionOffset, 11, -2, 5);
        position(buffer, 3, positionOffset, 8, 28, 9);
        assertEquals(new TerrainGeometry.Bounds(-3.2F, -2, 4, 19.5F, 28, 9),
                TerrainGeometry.Bounds.read(buffer, 4, positionOffset));
        assertEquals(dataStart, buffer.position());
        position(buffer, 3, positionOffset, 8, Float.NaN, 9);
        assertNull(TerrainGeometry.Bounds.read(buffer, 4, positionOffset));
        assertEquals(dataStart, buffer.position());
    }

    private static void position(ByteBuffer buffer, int vertex, int offset, float x, float y, float z) {
        int base = buffer.position() + vertex * TerrainGeometry.STRIDE + offset;
        buffer.putFloat(base, x).putFloat(base + Float.BYTES, y).putFloat(base + 2 * Float.BYTES, z);
    }
}
