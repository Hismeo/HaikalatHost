package com.haikalat.host.mixin;

import com.haikalat.host.frontend.blaze3d.TerrainBufferAccess;
import com.haikalat.host.frontend.scene.DirtySections;
import com.haikalat.host.frontend.scene.SectionAccess;
import com.haikalat.host.integration.HostOptions;
import com.haikalat.host.renderer.terrain.TerrainLayer;
import com.mojang.blaze3d.vertex.VertexBuffer;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.CompiledSection;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Arrays;
import java.util.Objects;

@Mixin(SectionRenderDispatcher.RenderSection.class)
abstract class RenderSectionMixin implements SectionAccess {
    @Shadow public abstract VertexBuffer getBuffer(RenderType type);
    @Shadow protected abstract boolean cancelTasks();

    @Override public void haikalatHost$cancelPending() { cancelTasks(); }
    @Unique private SectionPos haikalatHost$coordinates;
    @Unique private CompiledSection haikalatHost$compiled;
    @Unique private VertexBuffer[] haikalatHost$buffers;
    @Unique private int haikalatHost$resolvedLayers;
    @Unique private int haikalatHost$occupied = -1;

    @Unique
    private void haikalatHost$select(CompiledSection compiled) {
        haikalatHost$compiled = compiled;
        haikalatHost$resolvedLayers = 0;
        haikalatHost$occupied = -1;
        if (haikalatHost$buffers == null) haikalatHost$buffers = new VertexBuffer[4];
    }

    @Override
    public VertexBuffer haikalatHost$buffer(CompiledSection compiled, RenderType layer, int slot) {
        // Vanilla populates hasBlocks before setCompiled publishes the mesh. An upload or
        // sort on the same VBO still has an independent, live backing revision.
        if (compiled != haikalatHost$compiled) haikalatHost$select(compiled);
        int bit = 1 << slot;
        if ((haikalatHost$resolvedLayers & bit) == 0) {
            boolean empty = haikalatHost$occupied < 0 ? compiled.isEmpty(layer) : (haikalatHost$occupied & bit) == 0;
            haikalatHost$buffers[slot] = empty ? null : Objects.requireNonNull(getBuffer(layer));
            haikalatHost$resolvedLayers |= bit;
        }
        return haikalatHost$buffers[slot];
    }

    @Override
    public int haikalatHost$layerMask(CompiledSection compiled) {
        if (compiled != haikalatHost$compiled) haikalatHost$select(compiled);
        if (haikalatHost$occupied < 0) {
            haikalatHost$occupied = (compiled.isEmpty(RenderType.solid()) ? 0 : 1)
                    | (compiled.isEmpty(RenderType.cutoutMipped()) ? 0 : 2)
                    | (compiled.isEmpty(RenderType.cutout()) ? 0 : 4)
                    | (compiled.isEmpty(RenderType.translucent()) ? 0 : 8)
                    | (compiled.isEmpty(RenderType.tripwire()) ? 0 : 16);
        }
        return haikalatHost$occupied;
    }

    @Override
    public SectionPos haikalatHost$coordinates(BlockPos origin) {
        SectionPos cached = haikalatHost$coordinates;
        // RenderSection.setOrigin calls reset before mutating the position.
        if (cached == null) haikalatHost$coordinates = cached = SectionPos.of(origin);
        return cached;
    }

    @Inject(method = "<init>", at = @At("RETURN"))
    private void haikalatHost$trackTerrain(SectionRenderDispatcher dispatcher, int index, int x, int y, int z, CallbackInfo ci) {
        if (HostOptions.terrainEnabled() && ((Object) this).getClass() == SectionRenderDispatcher.RenderSection.class) {
            haikalatHost$track(TerrainLayer.SOLID, dispatcher);
            if (HostOptions.TERRAIN.cutouts()) {
                haikalatHost$track(TerrainLayer.CUTOUT_MIPPED, dispatcher);
                haikalatHost$track(TerrainLayer.CUTOUT, dispatcher);
            }
            if (HostOptions.TERRAIN.translucent()) haikalatHost$track(TerrainLayer.TRANSLUCENT, dispatcher);
        }
    }

    @Inject(method = "reset", at = @At("HEAD"))
    private void haikalatHost$retireTerrain(CallbackInfo ci) {
        if (((Object) this).getClass() != SectionRenderDispatcher.RenderSection.class) return;
        // ViewArea can repurpose this section without closing its vanilla buffers.
        haikalatHost$coordinates = null;
        haikalatHost$compiled = null;
        haikalatHost$resolvedLayers = 0;
        if (haikalatHost$buffers != null) Arrays.fill(haikalatHost$buffers, null);
        haikalatHost$retire(RenderType.solid());
        if (HostOptions.TERRAIN.cutouts()) {
            haikalatHost$retire(RenderType.cutoutMipped());
            haikalatHost$retire(RenderType.cutout());
        }
        if (HostOptions.TERRAIN.translucent()) haikalatHost$retire(RenderType.translucent());
    }

    @Inject(method = {"reset", "setDirty"}, at = @At("RETURN"))
    private void haikalatHost$notifyDirty(CallbackInfo ci) {
        if (HostOptions.WORLD_RENDERER) DirtySections.changed();
    }

    @Unique
    private void haikalatHost$track(TerrainLayer layer, SectionRenderDispatcher dispatcher) {
        VertexBuffer buffer = getBuffer(layer.type());
        if (buffer instanceof TerrainBufferAccess access && buffer.getClass() == VertexBuffer.class) {
            access.haikalatHost$trackTerrainGeometry(layer);
            if (HostOptions.DIRECT_UPLOAD && !layer.sorted() && (layer == TerrainLayer.SOLID || HostOptions.VIRTUAL_OPAQUE)
                    && buffer instanceof TerrainBufferAccess.Virtual virtual) {
                virtual.haikalatHost$ownOpaque(dispatcher);
            }
        }
    }

    @Unique
    private void haikalatHost$retire(RenderType layer) {
        if (getBuffer(layer) instanceof TerrainBufferAccess access) {
            var geometry = access.haikalatHost$geometry();
            if (geometry != null) geometry.resetSection();
        }
    }
}
