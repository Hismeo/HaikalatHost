package com.haikalat.check.benchmark;

import java.io.DataInputStream;
import java.io.IOException;
import java.util.BitSet;

final class Hks {
    static int count(DataInputStream data) throws IOException {
        if (data.readInt() != 0x484b5301) throw new IOException("Expected HKS1");
        int count = data.readInt();
        if (count < 1 || count > Runtime.getRuntime().maxMemory()/1024) throw new IOException("Invalid section count");
        return count;
    }

    static BitSet read(DataInputStream data) throws IOException {
        BitSet mask = new BitSet(4096);
        for (int row=0; row<256; row++) {
            for (int bits=data.readUnsignedShort(); bits!=0; bits&=bits-1) {
                mask.set(row*16 + Integer.numberOfTrailingZeros(bits));
            }
        }
        return mask;
    }

    // Independent breadth-first voxel walk. Face bits are WEST, EAST, NORTH, SOUTH, DOWN, UP.
    static long reference(BitSet mask, int[] queue) {
        long connected = 0;
        for (int cell = mask.nextClearBit(0); cell < 4096; cell = mask.nextClearBit(cell+1)) {
            int faces = 0, end = push(mask, queue, 0, cell);
            for (int start = 0; start < end; start++) {
                int p = queue[start], x = p & 15, z = (p >>> 4) & 15, y = p >>> 8;
                if (x == 0) faces |= 1; else end = push(mask, queue, end, p-1);
                if (x == 15) faces |= 2; else end = push(mask, queue, end, p+1);
                if (y == 0) faces |= 16; else end = push(mask, queue, end, p-256);
                if (y == 15) faces |= 32; else end = push(mask, queue, end, p+256);
                if (z == 0) faces |= 4; else end = push(mask, queue, end, p-16);
                if (z == 15) faces |= 8; else end = push(mask, queue, end, p+16);
            }
            for (int bit = 0; bit < 6; bit++) if ((faces & 1 << bit) != 0) connected |= (long)faces << (6*bit);
        }
        return connected;
    }

    private static int push(BitSet mask, int[] queue, int end, int p) {
        if (!mask.get(p)) {
            mask.set(p);
            queue[end++] = p;
        }
        return end;
    }

    private Hks() {}
}
