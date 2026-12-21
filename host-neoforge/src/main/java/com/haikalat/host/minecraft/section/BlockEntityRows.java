package com.haikalat.host.minecraft.section;

import com.haikalat.host.minecraft.access.BlockEntityRevision;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;

import java.util.ArrayList;
import java.util.Map;

/** Render-thread scratch for one dense, multi-level column. Never cache a renderer's decision. */
final class BlockEntityRows<T> {
    private final Int2ObjectOpenHashMap<ArrayList<BlockPos>> rows = new Int2ObjectOpenHashMap<>();
    private Map<BlockPos,T> entities;
    private int revision, count;

    void begin(Map<BlockPos,T> live, BlockEntityRevision stamp) {
        entities = live;
        revision = stamp.host$blockEntityRevision();
        count = live.size();
    }

    void add(BlockPos pos) {
        int y = pos.getY() >> 4;
        var row = rows.get(y);
        if (row == null) rows.put(y, row = new ArrayList<>());
        row.add(pos);
    }

    boolean active() { return entities != null; }

    boolean valid(BlockEntityRevision stamp) {
        // getBlockEntity may also expunge a removed entity, without calling removeBlockEntity.
        return active() && revision == stamp.host$blockEntityRevision() && entities.size() == count;
    }

    ArrayList<BlockPos> row(int y) { return rows.get(y); }
    T entity(BlockPos pos) { return entities.get(pos); }

    void clear() {
        entities = null;
        for (var row : rows.values()) row.clear();
    }
}
