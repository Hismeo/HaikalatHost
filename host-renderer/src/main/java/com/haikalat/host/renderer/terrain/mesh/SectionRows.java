package com.haikalat.host.renderer.terrain.mesh;

import com.haikalat.host.renderer.api.input.Cell;
import com.haikalat.host.renderer.api.input.SectionInput.Snapshot;
import java.util.function.BooleanSupplier;

/** X runs shared by face elimination and visibility flooding. Decode each interior
 * cell once. The six boundary planes are queried only where a fully occluding model touches them. */
final class SectionRows {
    private static final int OBJECTS = Cell.FLUID | Cell.BLOCK_ENTITY;
    private static final int DRAW = Cell.MODEL | OBJECTS;
    private static final int FULL_MODEL = Cell.MODEL | Cell.SOLID;
    private static final int COVERABLE = FULL_MODEL | Cell.DIRECTIONAL;
    final int[] occupied = new int[256];
    private final int[] active = new int[256], full = new int[256], directional = new int[256];
    private final byte[] flags = new byte[4096];
    private int west, east, north, south, down, up;

    int scan(Snapshot input, BooleanSupplier cancelled) {
        int count = 0;
        int[] decoded = input.decodedFlags();
        for (int y = 0; y < 16; y++) {
            if (cancelled.getAsBoolean()) return -1;
            for (int z = 0; z < 16; z++) {
                int row = y * 16 + z, first = Cell.index(0,y,z);
                int solid = 0, work = 0, cubes = 0, sides = 0;
                for (int x = 0; x < 16; x++) {
                    int f = decoded == null ? -1 : decoded[first+x];
                    if (f < 0) f = input.meshFlags(first+x);
                    if ((f & Cell.AIR) != 0) continue;
                    int bit = 1 << x;
                    if ((f & Cell.SOLID) != 0) solid |= bit;
                    if ((f & DRAW) == 0) continue;
                    flags[row * 16 + x] = (byte) f;
                    work |= bit;
                    if ((f & FULL_MODEL) == FULL_MODEL) {
                        cubes |= bit;
                        if ((f & (COVERABLE | OBJECTS)) == COVERABLE) sides |= bit;
                    }
                }
                occupied[row] = solid;
                count += Integer.bitCount(solid);
                active[row] = work;
                full[row] = cubes;
                directional[row] = sides;
            }
        }
        return count;
    }

    int select(Snapshot input, int y, int z) {
        int row = y * 16 + z;
        int cubes = full[row];
        if (cubes == 0) return active[row];
        int base = Cell.index(0,y,z);
        int solid = occupied[row];
        west = solid << 1;
        east = solid >>> 1;
        if ((cubes & 1) != 0 && solid(input,base-1)) west |= 1;
        if ((cubes & 0x8000) != 0 && solid(input,base+16)) east |= 0x8000;
        north = z > 0 ? occupied[row-1] : halo(input,base-Cell.STEP_Z,cubes);
        south = z < 15 ? occupied[row+1] : halo(input,base+Cell.STEP_Z,cubes);
        down = y > 0 ? occupied[row-16] : halo(input,base-Cell.STEP_Y,cubes);
        up = y < 15 ? occupied[row+16] : halo(input,base+Cell.STEP_Y,cubes);
        int hidden = directional[row] & west & east & north & south & down & up;
        return active[row] & ~hidden;
    }

    int flags(int y, int z, int x) { return flags[y*256 + z*16 + x] & 255; }

    /** Called for a fully occluding model in the last selected row, in Cell.Face order. */
    int candidates(int x) {
        int bit = 1 << x;
        return ((west & bit) == 0 ? 1 : 0) | ((east & bit) == 0 ? 2 : 0)
                | ((north & bit) == 0 ? 4 : 0) | ((south & bit) == 0 ? 8 : 0)
                | ((down & bit) == 0 ? 16 : 0) | ((up & bit) == 0 ? 32 : 0);
    }

    /** Sparse equivalent of select/candidates for a repaired cell. */
    static int candidates(Snapshot input, int cell) {
        return (solid(input,cell-1) ? 0 : 1) | (solid(input,cell+1) ? 0 : 2)
                | (solid(input,cell-Cell.STEP_Z) ? 0 : 4) | (solid(input,cell+Cell.STEP_Z) ? 0 : 8)
                | (solid(input,cell-Cell.STEP_Y) ? 0 : 16) | (solid(input,cell+Cell.STEP_Y) ? 0 : 32);
    }

    private static int halo(Snapshot input, int base, int columns) {
        int mask = 0;
        for (int bits = columns; bits != 0; bits &= bits - 1) {
            int x = Integer.numberOfTrailingZeros(bits);
            if (solid(input,base+x)) mask |= 1 << x;
        }
        return mask;
    }

    private static boolean solid(Snapshot input, int cell) {
        return (input.meshFlags(cell) & Cell.SOLID) != 0;
    }
}
