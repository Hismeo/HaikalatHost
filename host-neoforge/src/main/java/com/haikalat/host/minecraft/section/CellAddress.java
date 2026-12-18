package com.haikalat.host.minecraft.section;

import com.haikalat.host.renderer.api.input.Cell;

/** One lookup translates the renderer's halo cell into one of 27 immutable palettes plus local YZX. */
final class CellAddress {
    private static final short[] INTERIOR = new short[4096];
    private static final int[] SOURCES = new int[Cell.COUNT];
    static {
        for (int i=0;i<SOURCES.length;i++) {
            int x=Cell.x(i), y=Cell.y(i), z=Cell.z(i);
            int part=13+(x>>4)+3*(z>>4)+9*(y>>4);
            SOURCES[i] = part<<12 | (y&15)<<8 | (z&15)<<4 | (x&15);
            if (part == 13) INTERIOR[SOURCES[i] & 4095] = (short)i;
        }
    }

    static int interior(int packed) { return INTERIOR[packed]; }
    static int source(int cell) { return SOURCES[cell]; }

    static int cell(int x, int y, int z) {
        if (x < -1 || x > 16 || y < -1 || y > 16 || z < -1 || z > 16) return -1;
        return Cell.index(x,y,z);
    }

    private CellAddress() {}
}
