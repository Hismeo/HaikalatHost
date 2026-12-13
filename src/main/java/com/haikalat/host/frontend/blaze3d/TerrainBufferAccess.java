package com.haikalat.host.frontend.blaze3d;

import com.haikalat.host.renderer.terrain.TerrainGeometry;

/** Opt-in geometry revision attached to a stock terrain VBO. */
public interface TerrainBufferAccess {
    TerrainGeometry haikalatHost$geometry();
    void haikalatHost$trackTerrainGeometry(boolean sorted);
}
