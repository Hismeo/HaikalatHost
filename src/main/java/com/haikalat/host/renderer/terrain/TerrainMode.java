package com.haikalat.host.renderer.terrain;

/** Immutable at startup. This type is also read before Minecraft's renderer classes load. */
public enum TerrainMode {
    VANILLA, SOLID_DIRECT, SOLID_MDI, SOLID_CULL, OPAQUE, ORDERED;

    public static TerrainMode parse(String name) {
        return switch (name) {
            case "solid-direct" -> SOLID_DIRECT;
            case "solid" -> SOLID_MDI;
            case "solid-cull" -> SOLID_CULL;
            case "opaque" -> OPAQUE;
            case "ordered" -> ORDERED;
            default -> VANILLA;
        };
    }

    public boolean cutouts() { return this == OPAQUE || this == ORDERED; }
    public boolean translucent() { return this == ORDERED; }
    public boolean cull() { return this == SOLID_CULL; }
}
