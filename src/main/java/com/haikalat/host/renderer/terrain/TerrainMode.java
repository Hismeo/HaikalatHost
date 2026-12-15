package com.haikalat.host.renderer.terrain;

/** Immutable at startup. This type is also read before Minecraft's renderer classes load. */
public enum TerrainMode {
    VANILLA, SOLID_DIRECT, SOLID_MDI, SOLID_CULL, OPAQUE, ORDERED, ORDERED_CULL;

    public static TerrainMode parse(String name) {
        return switch (name) {
            case "solid-direct" -> SOLID_DIRECT;
            case "solid" -> SOLID_MDI;
            case "solid-cull" -> SOLID_CULL;
            case "opaque" -> OPAQUE;
            case "ordered" -> ORDERED;
            case "ordered-cull" -> ORDERED_CULL;
            default -> VANILLA;
        };
    }

    public boolean cutouts() { return this == OPAQUE || translucent(); }
    public boolean translucent() { return this == ORDERED || this == ORDERED_CULL; }
    public boolean cull() { return this == SOLID_CULL || this == ORDERED_CULL; }
}
