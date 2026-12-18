package com.haikalat.host.minecraft.neoforge.model;

import com.haikalat.host.minecraft.blaze3d.LayerConsumer;
import com.haikalat.host.renderer.api.input.SectionInput;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.chunk.RenderChunkRegion;
import net.minecraft.client.renderer.chunk.RenderRegionCache;
import net.minecraft.core.SectionPos;
import net.neoforged.neoforge.client.ClientHooks;
import net.neoforged.neoforge.client.event.AddSectionGeometryEvent.AdditionalSectionRenderer;
import java.util.List;

/** Only an extension explicitly requesting the native geometry context pays for a second region. */
public record ExtraGeometry(List<AdditionalSectionRenderer> emitters, RenderChunkRegion region) {
    @FunctionalInterface
    public interface AirDispatch {
        boolean finish(ClientLevel level,int x,int y,int z);
    }

    public static ExtraGeometry capture(ClientLevel level, SectionPos pos) {
        var emitters = ClientHooks.gatherAdditionalRenderers(pos.origin(),level);
        if (emitters.isEmpty()) return null;
        return new ExtraGeometry(List.copyOf(emitters),new RenderRegionCache().createRegion(level,pos,false));
    }

    public void append(SectionInput.VertexSink vertices) {
        var consumer = new LayerConsumer(vertices);
        ClientHooks.addAdditionalGeometry(emitters,consumer::layer,region,new PoseStack());
        consumer.finish();
    }
}
