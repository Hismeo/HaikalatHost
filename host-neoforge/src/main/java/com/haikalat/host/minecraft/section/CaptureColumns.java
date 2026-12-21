package com.haikalat.host.minecraft.section;

import com.haikalat.host.minecraft.access.BlockEntityRevision;
import com.haikalat.host.renderer.api.input.Cell;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.world.level.block.entity.BlockEntity;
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
        private BlockEntityRows<BlockEntity> index;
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
            LongOpenHashSet result=null;
            if (index!=null && index.active()) {
                if (index.valid((BlockEntityRevision)chunk)) {
                    var row=index.row(y);
                    if (row==null) return null;
                    for (int i=0;i<row.size();i++) {
                        var pos=row.get(i);
                        var entity=index.entity(pos);
                        if (entity==null || !global(dispatcher,entity)) continue;
                        if (result==null) result=new LongOpenHashSet();
                        result.add(pos.asLong());
                    }
                    return result;
                }
                index.clear();
            } else if ((entityRows & 1L << y)==0) return null;

            // Build only on the first *requested* occupied layer, during its existing scan.
            // Neighbour-only columns, sparse columns and custom chunk implementations pay no index cost.
            var blocks=chunk.getBlockEntities();
            if (blocks.size()>=32 && Long.bitCount(entityRows)>1 && chunk.getClass()==LevelChunk.class
                    && blocks.getClass()==Object2ObjectOpenHashMap.class && chunk instanceof BlockEntityRevision stamp) {
                if (index==null) index=new BlockEntityRows<>();
                index.begin(blocks,stamp);
                // Stock fastutil's key iterator has the same order as its entry iterator,
                // without allocating an entry object for every position on every floor.
                for (var pos:blocks.keySet()) {
                    index.add(pos);
                    if ((pos.getY()>>4)==y && global(dispatcher,blocks.get(pos))) {
                        if (result==null) result=new LongOpenHashSet();
                        result.add(pos.asLong());
                    }
                }
                return result;
            }
            for (var entry:blocks.entrySet()) {
                var pos=entry.getKey();
                if ((pos.getY()>>4)!=y) continue;
                var entity=entry.getValue();
                if (global(dispatcher,entity)) {
                    if (result==null) result=new LongOpenHashSet();
                    result.add(pos.asLong());
                }
            }
            return result;
        }

        private static boolean global(BlockEntityRenderDispatcher dispatcher, BlockEntity entity) {
            var renderer=dispatcher.getRenderer(entity);
            return renderer!=null && renderer.shouldRenderOffScreen(entity);
        }

        private void release() {
            chunk = null;
            light = 0;
            // Snapshots still reference the map. Drop it without mutating it.
            auxiliary = null;
            readAuxiliary = false;
            entityRows = 0;
            if (index!=null && index.active()) index.clear();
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
