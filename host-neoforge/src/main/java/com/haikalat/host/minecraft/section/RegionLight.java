package com.haikalat.host.minecraft.section;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.lighting.LayerLightEventListener;
import net.minecraft.world.level.lighting.LevelLightEngine;

/** Some model extensions ask for a light engine. They see the same copied layers as ordinary meshes. */
final class RegionLight extends LevelLightEngine {
    private final LayerLightEventListener block, sky;

    RegionLight(Region region) {
        super(region,false,false);
        block = new Layer(region,LightLayer.BLOCK);
        sky = new Layer(region,LightLayer.SKY);
    }

    @Override public LayerLightEventListener getLayerListener(LightLayer layer) {
        return layer == LightLayer.SKY ? sky : block;
    }

    @Override public int getRawBrightness(BlockPos pos, int amount) {
        return Math.max(block.getLightValue(pos),sky.getLightValue(pos)-amount);
    }

    private record Layer(Region region, LightLayer type) implements LayerLightEventListener {
        @Override public DataLayer getDataLayerData(SectionPos pos) {
            var part = region.part(pos.x(),pos.y(),pos.z());
            if (part == null) return null;
            var data = type == LightLayer.SKY ? part.sky() : part.block();
            return data == null ? null : data.copy();
        }
        @Override public int getLightValue(BlockPos pos) { return region.getBrightness(type,pos); }
        @Override public boolean hasLightWork() { return false; }
        @Override public int runLightUpdates() { return 0; }
        @Override public void checkBlock(BlockPos pos) { throw readOnly(); }
        @Override public void updateSectionStatus(SectionPos pos, boolean empty) { throw readOnly(); }
        @Override public void setLightEnabled(ChunkPos chunk, boolean enabled) { throw readOnly(); }
        @Override public void propagateLightSources(ChunkPos pos) { throw readOnly(); }
        private UnsupportedOperationException readOnly() { return new UnsupportedOperationException("Read-only light snapshot"); }
    }
}
