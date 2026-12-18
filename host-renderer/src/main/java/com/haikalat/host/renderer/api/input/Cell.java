package com.haikalat.host.renderer.api.input;

/** 16³ cells plus a one-cell halo. Layout is X, Z, Y, with X contiguous. */
public final class Cell {
    public static final int STEP_X = 1, STEP_Z = 18, STEP_Y = 324, COUNT = 18 * 18 * 18;
    public static final int AIR = 1, SOLID = 2, MODEL = 4, FLUID = 8, BLOCK_ENTITY = 16,
            FULL = 32, BLOCKS_LIGHT = 64;
    /** All model faces have a cull direction. Only fixed models can promise this. */
    public static final int DIRECTIONAL = 128;
    public static int index(int x, int y, int z) { return (x + 1) + (z + 1) * STEP_Z + (y + 1) * STEP_Y; }
    public static int x(int i) { return i % 18 - 1; }
    public static int z(int i) { return i / 18 % 18 - 1; }
    public static int y(int i) { return i / 324 - 1; }
    public static long section(int x, int y, int z) {
        return ((long)x & 0x3fffffL) << 42 | ((long)z & 0x3fffffL) << 20 | y & 0xfffffL;
    }
    public static long column(int x, int z) { return (long)z << 32 | x & 0xffffffffL; }
    public static long block(int x, int y, int z) {
        return ((long)x & 0x3ffffffL) << 38 | ((long)z & 0x3ffffffL) << 12 | y & 0xfffL;
    }
    public enum Face {
        WEST(-1,0,0), EAST(1,0,0), NORTH(0,0,-1), SOUTH(0,0,1), DOWN(0,-1,0), UP(0,1,0);
        public final int x, y, z, step, bit;
        Face(int x, int y, int z) {
            this.x=x; this.y=y; this.z=z;
            step = x + STEP_Y*y + STEP_Z*z;
            bit = 1 << ordinal();
        }
        public int oppositeBit() { return 1 << (ordinal() ^ 1); }
    }
    private Cell() {}
}
