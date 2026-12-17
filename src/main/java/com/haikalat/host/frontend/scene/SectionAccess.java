package com.haikalat.host.frontend.scene;

import com.mojang.blaze3d.vertex.VertexBuffer;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.CompiledSection;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;

/** Render-thread views keyed by the section's position and published compilation, not its mutable BlockPos. */
public interface SectionAccess {
    SectionPos haikalatHost$coordinates(BlockPos origin);
    /** Cancel obsolete publications when the replacement is still waiting for neighbor chunks. */
    void haikalatHost$cancelPending();
    /** The exact VBO for an occupied layer, or null for a confirmed empty layer. */
    VertexBuffer haikalatHost$buffer(CompiledSection compiled, RenderType layer, int slot);
    /** Occupied stock layers in TerrainLayer order, with Tripwire at bit 4. */
    int haikalatHost$layerMask(CompiledSection compiled);
}
