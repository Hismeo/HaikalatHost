package com.haikalat.host.minecraft.section;

import com.haikalat.host.renderer.api.input.Cell;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;

import java.util.ArrayList;
import java.util.Arrays;

/** Render-thread cache for one admission pass. Workers retain individual immutable parts, never a column. */
final class CaptureColumns {
    static final class Column {
        LevelChunk chunk;
        Region.Part[] parts;
        byte light;
        private boolean readAuxiliary;
        private long entityRows;
        private Long2IntOpenHashMap auxiliary;

        Long2IntOpenHashMap auxiliary() {
            if (!readAuxiliary) {
                readAuxiliary = true;
                var blocks = chunk.getBlockEntities();
                if (!blocks.isEmpty()) {
                    var manager = chunk.getAuxLightManager(chunk.getPos());
                    for (var pos : blocks.keySet()) {
                        entityRows |= 1L << (pos.getY()>>4);
                        if (manager == null) continue;
                        int light = manager.getLightAt(pos);
                        if (light <= 0) continue;
                        if (auxiliary == null) auxiliary = new Long2IntOpenHashMap();
                        auxiliary.put(pos.asLong(),light);
                    }
                }
            }
            return auxiliary;
        }

        LongOpenHashSet globals(int y,BlockEntityRenderDispatcher dispatcher) {
            // Auxiliary light already visited the keys. A modded dimension with
            // more than 64 sections may get extra hits but never a false negative.
            if ((entityRows & 1L << y)==0) return null;
            LongOpenHashSet result=null;
            for (var entry:chunk.getBlockEntities().entrySet()) {
                if ((entry.getKey().getY()>>4)!=y) continue;
                var entity=entry.getValue();
                var renderer=dispatcher.getRenderer(entity);
                if (renderer!=null && renderer.shouldRenderOffScreen(entity)) {
                    if (result==null) result=new LongOpenHashSet();
                    result.add(entry.getKey().asLong());
                }
            }
            return result;
        }

        private void release() {
            chunk = null;
            light = 0;
            // Snapshots still reference the map. Drop it without mutating it.
            auxiliary = null;
            readAuxiliary = false;
            entityRows = 0;
            if (parts != null) Arrays.fill(parts,null);
        }
    }

    private final ClientChunkCache source;
    private final Long2ObjectOpenHashMap<Column> active = new Long2ObjectOpenHashMap<>();
    private final ArrayList<Column> pool = new ArrayList<>();
    private int used;

    CaptureColumns(ClientChunkCache source) { this.source = source; }

    Column get(int x,int z) {
        long key = Cell.column(x,z);
        Column column = active.get(key);
        if (column != null) return column;
        if (used == pool.size()) pool.add(new Column());
        column = pool.get(used++);
        column.chunk = source.getChunk(x,z,ChunkStatus.FULL,false);
        active.put(key,column);
        return column;
    }

    void invalidate(int x,int z) {
        // A geometry callback may invalidate its own region before it returns.
        // Do not recycle an entry that is still on the capture stack.
        active.remove(Cell.column(x,z));
    }

    void finish() {
        active.clear();
        while (used > 0) pool.get(--used).release();
    }
}
