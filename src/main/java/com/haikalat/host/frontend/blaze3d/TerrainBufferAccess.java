package com.haikalat.host.frontend.blaze3d;

import com.haikalat.host.renderer.terrain.TerrainGeometry;
import com.haikalat.host.renderer.terrain.TerrainLayer;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;

/** Opt-in geometry revision attached to a stock terrain VBO. */
public interface TerrainBufferAccess {
    TerrainGeometry haikalatHost$geometry();
    void haikalatHost$trackTerrainGeometry(TerrainLayer layer);

    /** Render-thread adapter boundary. The original name can be retained until vanilla closes it. */
    int haikalatHost$exposeVertexBufferId();

    /** Installed only for the direct-upload experiment. */
    interface Virtual {
        void haikalatHost$ownOpaque(SectionRenderDispatcher dispatcher);
    }
}
