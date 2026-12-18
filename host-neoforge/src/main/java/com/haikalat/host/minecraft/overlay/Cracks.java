package com.haikalat.host.minecraft.overlay;

import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.model.ModelBakery;
import net.minecraft.server.level.BlockDestructionProgress;
import java.util.SortedSet;

public record Cracks(Minecraft game,Long2ObjectMap<SortedSet<BlockDestructionProgress>> progress) {
    public int stage(long key) {
        var set=progress.get(key);
        return set==null || set.isEmpty() ? -1 : set.last().getProgress();
    }
    public int texture(int stage) {
        return stage<0 || stage>=ModelBakery.BREAKING_LOCATIONS.size()?0:
                game.getTextureManager().getTexture(ModelBakery.BREAKING_LOCATIONS.get(stage)).getId();
    }
}
