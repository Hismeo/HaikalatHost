package com.haikalat.host.minecraft.neoforge.model;

import com.haikalat.host.minecraft.blaze3d.LayerConsumer;
import com.haikalat.host.renderer.api.input.SectionInput;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.chunk.RenderChunk;
import net.minecraft.client.renderer.chunk.RenderChunkRegion;
import net.minecraft.client.renderer.chunk.RenderRegionCache;
import net.minecraft.core.SectionPos;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.util.ZeroBitStorage;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.EmptyLevelChunk;
import net.minecraft.world.level.chunk.HashMapPalette;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.LinearPalette;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.SingleValuePalette;
import net.neoforged.neoforge.client.ClientHooks;
import net.neoforged.neoforge.client.event.AddSectionGeometryEvent.AdditionalSectionRenderer;
import java.util.Arrays;
import java.util.List;

/** Only an extension explicitly requesting the native geometry context pays for a second region. */
public record ExtraGeometry(List<AdditionalSectionRenderer> emitters, RenderChunkRegion region) {
    @FunctionalInterface
    public interface AirDispatch {
        boolean finish(ClientLevel level,int x,int y,int z);
    }

    /** Owner-thread state. No native cache until the first renderer is actually registered. */
    public static final class Capture {
        private static final int ALL_COLUMNS = (1<<9)-1;
        private final ClientLevel level;
        private RenderRegionCache regions;
        private boolean gathering;

        public Capture(ClientLevel level) { this.level=level; }
        public void clear() { regions=null; }

        public ExtraGeometry capture(SectionPos pos) {
            boolean nested = gathering;
            gathering = true;
            try {
                var emitters = ClientHooks.gatherAdditionalRenderers(pos.origin(),level);
                if (emitters.isEmpty()) return null;
                var frozen = List.copyOf(emitters);
                var cache = regions;
                int shared = 0;
                if (nested || level.getClass()!=ClientLevel.class || level.getChunkSource().getClass()!=ClientChunkCache.class) {
                    cache = new RenderRegionCache();
                } else {
                    if (cache!=null) shared=validate(cache,pos);
                    if (shared==0) cache = regions = new RenderRegionCache();
                }
                // Only the column copies are shared. NeoForge snapshots model data for this Y range anew.
                var region=cache.createRegion(level,pos,false);
                detachSingles(cache,pos,ALL_COLUMNS ^ shared);
                return new ExtraGeometry(frozen,region);
            } catch (RuntimeException | Error failure) {
                clear();
                throw failure;
            } finally {
                gathering = nested;
            }
        }

        // A listener can edit a chunk without sending a dirty notification. Check the actual frozen
        // data after dispatch. Evicting a cache entry never changes a region already handed to a worker.
        private int validate(RenderRegionCache cache,SectionPos pos) {
            int shared=0;
            for (int i=0;i<9;i++) {
                int x=pos.x()+i%3-1, z=pos.z()+i/3-1;
                long key=ChunkPos.asLong(x,z);
                var previous=cache.chunkInfoCache.get(key);
                var live=level.getChunk(x,z);
                if (live.getClass()==EmptyLevelChunk.class) {
                    cache.chunkInfoCache.remove(key);
                    continue;
                }
                // Even a newly visible custom chunk could run a callback while vanilla copies it,
                // changing a later column. Never mix such copies with already validated snapshots.
                if (live.getClass()!=LevelChunk.class) return 0;
                var frozen=previous!=null && previous.chunk()==live ? previous.renderChunk() : null;
                var parts=live.getSections();
                boolean same=frozen!=null && parts.length==frozen.sections.size() && sameEntities(live,frozen);
                for (int y=0;y<parts.length;y++) {
                    var part=parts[y];
                    if (part.getClass()!=LevelChunkSection.class || part.getStates().getClass()!=PalettedContainer.class) return 0;
                    if (!same) continue;
                    var copy=frozen.sections.get(y);
                    same=part.hasOnlyAir() ? copy==null : copy!=null && sameBlocks(part.getStates(),copy);
                }
                if (same) shared|=1<<i;
                else if (previous!=null) cache.chunkInfoCache.remove(key);
            }
            return shared;
        }

        // Only fresh columns are still private. Other regions may already be in use on workers.
        private static void detachSingles(RenderRegionCache cache,SectionPos pos,int fresh) {
            while (fresh!=0) {
                int i=Integer.numberOfTrailingZeros(fresh);
                fresh &= fresh-1;
                long key=ChunkPos.asLong(pos.x()+i%3-1,pos.z()+i/3-1);
                var parts=cache.chunkInfoCache.get(key).renderChunk().sections;
                if (parts!=null) isolateSingles(parts);
            }
        }
    }

    // In 1.21.1 SingleValuePalette.copy() returns itself. A full packet read can rewrite that value.
    static <T> void isolateSingles(List<PalettedContainer<T>> parts) {
        for (int y=0;y<parts.size();y++) {
            var copy=parts.get(y);
            if (copy!=null && copy.getClass()==PalettedContainer.class
                    && copy.data.palette().getClass()==SingleValuePalette.class) parts.set(y,copy.recreate());
        }
    }

    private static boolean sameEntities(LevelChunk live,RenderChunk frozen) {
        var entities=live.getBlockEntities();
        if (entities.size()!=frozen.blockEntities.size()) return false;
        if (entities.isEmpty()) return true;
        for (var entry:entities.entrySet()) {
            if (frozen.blockEntities.get(entry.getKey())!=entry.getValue()) return false;
        }
        return true;
    }

    static boolean sameBlocks(PalettedContainer<?> live,PalettedContainer<?> frozen) {
        if (live.getClass()!=PalettedContainer.class || frozen.getClass()!=PalettedContainer.class) return false;
        var a=live.data;
        var b=frozen.data;
        var storage=a.storage();
        if (storage.getClass()!=b.storage().getClass() || storage.getSize()!=b.storage().getSize()) return false;
        if (storage.getClass()==ZeroBitStorage.class) {
            return a.palette().getClass()==SingleValuePalette.class && b.palette().getClass()==SingleValuePalette.class
                    && a.palette().valueFor(0)==b.palette().valueFor(0);
        }
        var palette=a.palette();
        if (palette.getClass()!=b.palette().getClass()
                || palette.getClass()!=LinearPalette.class && palette.getClass()!=HashMapPalette.class) return false;
        if (storage.getClass()!=SimpleBitStorage.class || storage.getBits()!=b.storage().getBits()
                || !Arrays.equals(storage.getRaw(),b.storage().getRaw())) return false;
        int count=palette.getSize();
        if (count!=b.palette().getSize()) return false;
        for (int i=0;i<count;i++) if (palette.valueFor(i)!=b.palette().valueFor(i)) return false;
        return true;
    }

    public void append(SectionInput.VertexSink vertices) {
        var consumer = new LayerConsumer(vertices);
        ClientHooks.addAdditionalGeometry(emitters,consumer::layer,region,new PoseStack());
        consumer.finish();
    }
}
