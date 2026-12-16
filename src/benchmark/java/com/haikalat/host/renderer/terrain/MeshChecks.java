package com.haikalat.host.renderer.terrain;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Objects;
import java.util.function.IntUnaryOperator;

/** Independent, untimed comparison with the production readers and their ordered index output. */
final class MeshChecks {
    private final ByteBuffer indices = ByteBuffer.allocate(QuadFaces.SEQUENTIAL_INDICES * 2)
            .order(ByteOrder.LITTLE_ENDIAN);

    void check(ByteBuffer source, TerrainGeometry.Bounds bounds, IntUnaryOperator mask, IntUnaryOperator count) {
        int vertices = source.remaining() / 32, quads = vertices / 4;
        if (!Objects.equals(TerrainGeometry.Bounds.read(source, vertices, 0), bounds))
            throw new IllegalStateException("Incorrect bounds");
        QuadFaces faces = QuadFaces.read(source, vertices);
        for (int side = 0; side < 6; side++) {
            int bit = 1 << side;
            int hidden = faces == null ? 0 : quads - faces.remaining(bit);
            if (count.applyAsInt(side) != hidden) throw new IllegalStateException("Incorrect face count");
            indices.clear();
            if (faces != null) faces.write(indices, bit);
            indices.flip();
            int kept = 0;
            for (int q = 0; q < quads; q++) {
                if ((mask.applyAsInt(q) & bit) != 0) continue;
                if (faces != null) {
                    if (Short.toUnsignedInt(indices.getShort()) != q * 4)
                        throw new IllegalStateException("Incorrect face order at " + q);
                    indices.position(indices.position() + 10);
                }
                kept++;
            }
            if (kept != quads - hidden || indices.hasRemaining())
                throw new IllegalStateException("Incorrect face mask for side " + side);
        }
    }
}
