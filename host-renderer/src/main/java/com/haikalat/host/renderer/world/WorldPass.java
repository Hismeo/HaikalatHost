package com.haikalat.host.renderer.world;

/** Pure CPU stage identifiers. AFTER_LEVEL belongs to GameRenderer. */
public enum WorldPass {
    PREPARE, SKY, VISIBILITY, BUILD, SOLID, MIPPED, CUTOUT, ENTITIES, BLOCK_ENTITIES,
    DAMAGE, OVERLAYS, SOLID_PARTICLES, TRANSLUCENT, FLUSH, TRIPWIRE, PARTICLES, CLOUDS, WEATHER, DEBUG
}
