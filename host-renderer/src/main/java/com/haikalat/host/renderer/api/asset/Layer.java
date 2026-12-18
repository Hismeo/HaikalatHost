package com.haikalat.host.renderer.api.asset;

/** Terrain layer order is also the storage index. */
public enum Layer {
    SOLID, CUTOUT_MIPPED, CUTOUT, TRANSLUCENT, TRIPWIRE;
    public static final int COUNT = values().length;
}
