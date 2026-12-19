package com.haikalat.host.renderer.api.input;

/** Sources that can freeze an incomplete neighborhood and resolve unknown cells as air. */
public interface BorderInput extends SectionInput {
    @Override View capture(int x, int y, int z);

    interface View extends Snapshot {
        /** Eight bits in the 3x3 horizontal footprint. The center is never missing. */
        int missingColumns();
        /** Additional dependencies of the last model or tint lookup, consumed once per cell. */
        default int takeDependencies() { return 0; }
        /** Patches read a sparse set of cells. Initialize lookups without decoding the whole palette. */
        default void beginPatch() {}
    }

    static int column(int dx, int dz) {
        return 1 << (4 + dx + dz * 3);
    }

    static int footprint(int x, int z, int radius) {
        int columns = 0b010_010_010;
        int rows = 0b000_111_000;
        if (x < radius) columns |= 0b001_001_001;
        if (x + radius >= 16) columns |= 0b100_100_100;
        if (z < radius) rows |= 0b000_000_111;
        if (z + radius >= 16) rows |= 0b111_000_000;
        return columns & rows & ~column(0,0);
    }
}
