package com.haikalat.host.renderer.terrain;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

/**
 * Isolated full-cube experiment. No world, model callbacks, MeshData or GL objects on the worker.
 * A builder and its output belong to one job until upload/cancellation. Do not start another
 * build on this instance while a consumer still holds a view.
 */
final class NativeSolidBuilder {
    // A line of 16 cells has at most eight occupied runs. Two endpoints per run, 256 lines per axis.
    static final int MAX_QUADS = 3 * 256 * 16;
    private static final int ROW = 18;
    private static final int CENTER = 0xffff << 1;

    /** One resolved material, no per-corner lighting, rotations or random variants. Color is ABGR. */
    record Material(int abgr, int light, float u0, float v0, float u1, float v1) {}

    /**
     * Occupied means a proven opaque unit cube of the given material. The six neighbor planes
     * contain only occluders. Input rows are [y][z], low bit = x0. Planes are -X,+X,-Y,+Y,-Z,+Z,
     * each 16 shorts. X planes use [y] bits z, Y planes [z] bits x, Z planes [y] bits x.
     */
    static final class Snapshot {
        private final int[] rows = new int[ROW * ROW];
        private final Material material;

        Snapshot(short[] occupied, short[] planes, Material material) {
            if (occupied.length != 256 || planes.length != 96 || material == null)
                throw new IllegalArgumentException("Incomplete cube section");
            this.material = material;
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    int west = (planes[y] >>> z) & 1;
                    int east = (planes[y + 16] >>> z) & 1;
                    rows[(z + 1) * ROW + y + 1] = (Short.toUnsignedInt(occupied[y * 16 + z]) << 1)
                            | west | (east << 17);
                }
                rows[y + 1] = Short.toUnsignedInt(planes[64 + y]) << 1;
                rows[17 * ROW + y + 1] = Short.toUnsignedInt(planes[80 + y]) << 1;
            }
            for (int z = 0; z < 16; z++) {
                rows[(z + 1) * ROW] = Short.toUnsignedInt(planes[32 + z]) << 1;
                rows[(z + 1) * ROW + 17] = Short.toUnsignedInt(planes[48 + z]) << 1;
            }
        }
    }

    // Unit-cube corners. Bit 0 selects max X, bit 1 max Y, bit 2 max Z.
    private static final int[][] CORNERS = {
            {2, 0, 4, 6}, {7, 5, 1, 3}, {4, 0, 1, 5}, {2, 6, 7, 3}, {3, 1, 0, 2}, {6, 4, 5, 7}
    };
    private final ByteBuffer vertices = ByteBuffer.allocateDirect(MAX_QUADS * 4 * TerrainGeometry.STRIDE)
            .order(ByteOrder.LITTLE_ENDIAN).limit(0);
    private final byte[] directions = new byte[MAX_QUADS];
    private final int[] counts = new int[6];
    private int minX, minY, minZ, maxX, maxY, maxZ;
    private TerrainGeometry.Bounds bounds;

    /** The geometry-only option is the control for measuring post-build metadata scans. */
    void build(Snapshot section, boolean metadata) {
        vertices.clear();
        bounds = null;
        minX = minY = minZ = 16;
        maxX = maxY = maxZ = 0;
        Arrays.fill(counts, 0);
        int[] rows = section.rows;
        // BlockPos.betweenClosed order, then DOWN, UP, NORTH, SOUTH, WEST, EAST per cube.
        for (int z = 0; z < 16; z++) {
            for (int y = 0; y < 16; y++) {
                int i = (z + 1) * ROW + y + 1;
                int row = rows[i], occupied = row & CENTER;
                int down = occupied & ~rows[i - 1], up = occupied & ~rows[i + 1];
                int north = occupied & ~rows[i - ROW], south = occupied & ~rows[i + ROW];
                int west = occupied & ~(row << 1), east = occupied & ~(row >>> 1);
                for (int bits = down | up | north | south | west | east; bits != 0; bits &= bits - 1) {
                    int bit = Integer.lowestOneBit(bits), x = Integer.numberOfTrailingZeros(bit) - 1;
                    if ((down & bit) != 0) face(section.material, metadata, x, y, z, 2);
                    if ((up & bit) != 0) face(section.material, metadata, x, y, z, 3);
                    if ((north & bit) != 0) face(section.material, metadata, x, y, z, 4);
                    if ((south & bit) != 0) face(section.material, metadata, x, y, z, 5);
                    if ((west & bit) != 0) face(section.material, metadata, x, y, z, 0);
                    if ((east & bit) != 0) face(section.material, metadata, x, y, z, 1);
                }
            }
        }
        vertices.flip();
        if (metadata && vertices.hasRemaining())
            bounds = new TerrainGeometry.Bounds(minX, minY, minZ, maxX, maxY, maxZ);
    }

    private void face(Material material, boolean metadata, int x, int y, int z, int side) {
        if (metadata) {
            // Only emitted vertices count. Neighbor planes can hide five faces of a boundary cube.
            minX = Math.min(minX, side == 1 ? x + 1 : x);
            minY = Math.min(minY, side == 3 ? y + 1 : y);
            minZ = Math.min(minZ, side == 5 ? z + 1 : z);
            maxX = Math.max(maxX, side == 0 ? x : x + 1);
            maxY = Math.max(maxY, side == 2 ? y : y + 1);
            maxZ = Math.max(maxZ, side == 4 ? z : z + 1);
            directions[vertices.position() / (4 * TerrainGeometry.STRIDE)] = (byte) (1 << side);
            counts[side]++;
        }
        int normal = ((side & 1) == 0 ? 129 : 127) << (8 * (side >> 1));
        int[] corners = CORNERS[side];
        for (int i = 0; i < 4; i++) {
            int c = corners[i];
            vertices.putFloat(x + (c & 1)).putFloat(y + ((c >> 1) & 1)).putFloat(z + (c >> 2))
                    .putInt(material.abgr).putFloat(i < 2 ? material.u0 : material.u1)
                    .putFloat(i == 1 || i == 2 ? material.v1 : material.v0)
                    .putInt(material.light).putInt(normal); // includes a deterministic zero padding byte
        }
    }

    ByteBuffer vertices() { return vertices.asReadOnlyBuffer().order(vertices.order()); }
    int quads() { return vertices.limit() / (4 * TerrainGeometry.STRIDE); }
    int indexCount() { return quads() * 6; }
    TerrainGeometry.Bounds bounds() { return bounds; }
    int count(int side) { return counts[side]; }

    int faceMask(int quad) {
        if (bounds == null || quad < 0 || quad >= quads()) throw new IllegalStateException("No face metadata");
        return directions[quad];
    }
}
