package com.haikalat.host.renderer.terrain;

/** Vertex bytes only. An explicit ceiling bounds physical blocks for the lifetime of one world. */
public record ArenaLayout(int initialBytes, int maximumBytes, int growthBytes, int budgetLayers, int preferredLayer) {
    public static final int FIRST_FIT = -1;
    public static final int ON_GROWTH = -2;
    public static final int RELOCATE = -3;

    public ArenaLayout(int initialBytes, int maximumBytes, int growthBytes, int budgetLayers) {
        this(initialBytes, maximumBytes, growthBytes, budgetLayers, FIRST_FIT);
    }

    public ArenaLayout {
        if (initialBytes <= 0 || initialBytes > maximumBytes || maximumBytes > 512 << 20 || growthBytes <= 0
                || (initialBytes | maximumBytes | growthBytes) % TerrainGeometry.STRIDE != 0
                || budgetLayers < 0 || budgetLayers > 4 || budgetLayers == 0 && maximumBytes != initialBytes
                || preferredLayer < RELOCATE || preferredLayer >= budgetLayers
                || preferredLayer != FIRST_FIT && (budgetLayers == 0 || maximumBytes == initialBytes))
            throw new IllegalArgumentException("Invalid terrain vertex arena layout");
    }

    public static ArenaLayout fixed(int capacity) { return new ArenaLayout(capacity, capacity, capacity, 0); }
    public boolean adaptive() { return budgetLayers > 0; }
    int maxBlocks() { return 1 + Math.ceilDiv(maximumBytes - initialBytes, growthBytes); }
}
