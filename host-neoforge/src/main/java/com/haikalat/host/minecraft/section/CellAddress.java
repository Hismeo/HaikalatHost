package com.haikalat.host.minecraft.section;

import com.haikalat.host.renderer.api.input.Cell;

/** One lookup translates the renderer's halo cell into one of 27 immutable palettes plus local YZX. */
final class CellAddress {
    static final int CENTER=1<<13, ALL=(1<<27)-1;
    // Only shell cells can need more than the central section. Precompute the
    // union of face, edge and corner parts a one-cell light/occlusion halo touches.
    private static final short[] SHELL=new short[4096-14*14*14];
    private static final int[] HALO=new int[SHELL.length];
    private static final short[] INTERIOR = new short[4096];
    private static final int[] SOURCES = new int[Cell.COUNT];
    static {
        for (int i=0;i<SOURCES.length;i++) {
            int x=Cell.x(i), y=Cell.y(i), z=Cell.z(i);
            int part=13+(x>>4)+3*(z>>4)+9*(y>>4);
            SOURCES[i] = part<<12 | (y&15)<<8 | (z&15)<<4 | (x&15);
            if (part == 13) INTERIOR[SOURCES[i] & 4095] = (short)i;
        }
        int size=0;
        for (int i=0;i<4096;i++) {
            int x=i&15,z=(i>>4)&15,y=i>>8;
            int mask=CENTER;
            if (x==0) mask|=mask>>1;
            if (x==15) mask|=mask<<1;
            if (z==0) mask|=mask>>3;
            if (z==15) mask|=mask<<3;
            if (y==0) mask|=mask>>9;
            if (y==15) mask|=mask<<9;
            if (mask==CENTER) continue;
            SHELL[size]=(short)i;
            HALO[size++]=mask;
        }
    }

    static int footprint(java.util.function.IntPredicate occupied) {
        int mask=CENTER;
        for (int i=0; i<SHELL.length && mask!=ALL; i++)
            if ((mask&HALO[i])!=HALO[i] && occupied.test(SHELL[i])) mask|=HALO[i];
        return mask;
    }

    static int interior(int packed) { return INTERIOR[packed]; }
    static int source(int cell) { return SOURCES[cell]; }

    static int cell(int x, int y, int z) {
        if (x < -1 || x > 16 || y < -1 || y > 16 || z < -1 || z > 16) return -1;
        return Cell.index(x,y,z);
    }

    private CellAddress() {}
}
