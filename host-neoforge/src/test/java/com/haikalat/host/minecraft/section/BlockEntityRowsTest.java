package com.haikalat.host.minecraft.section;

import com.haikalat.host.minecraft.access.BlockEntityRevision;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class BlockEntityRowsTest {
    private int version;
    private final BlockEntityRevision stamp=()->version;
    private final Object2ObjectOpenHashMap<BlockPos,Integer> entries=new Object2ObjectOpenHashMap<>();
    private final BlockEntityRows<Integer> rows=new BlockEntityRows<>();

    private void index() {
        rows.begin(entries,stamp);
        for (var pos:entries.keySet()) rows.add(pos);
    }

    @Test void denseLayersVisitOnlyTheirOwnKeysInOriginalOrderEvenAcrossMaskAliases() {
        int[] heights={-4,-3,0,1,2,5,6,7,8,60,61,64};
        for (int y:heights) for (int i=0;i<64;i++)
            entries.put(new BlockPos(i&15,(y<<4)+(i>>4),3), Integer.valueOf(i));
        index();
        int visited=0;
        for (int y:heights) {
            // fastutil's spliterator has a different order than the production entry iterator.
            var expected=new ArrayList<BlockPos>();
            for (var entry:entries.entrySet()) if ((entry.getKey().getY()>>4)==y) expected.add(entry.getKey());
            assertEquals(expected,rows.row(y));
            visited+=rows.row(y).size();
        }
        assertEquals(entries.size(),visited);
        assertNull(rows.row(128));
    }

    @Test void reuseReadsCurrentValuesAndRejectsSameSizeReplacementsAndImplicitRemoval() {
        var first=new BlockPos(0,32,0);
        var next=new BlockPos(0,64,0);
        entries.put(first,Integer.valueOf(1));
        index();
        assertTrue(rows.valid(stamp));
        entries.put(first,Integer.valueOf(5));
        assertEquals(Integer.valueOf(5),rows.entity(first));
        version++;
        entries.remove(first);
        entries.put(next,Integer.valueOf(7));
        assertFalse(rows.valid(stamp));
        rows.clear();
        assertFalse(rows.active());
        assertTrue(rows.row(2).isEmpty());
        index();
        assertTrue(rows.row(2).isEmpty());
        assertEquals(List.of(next),rows.row(4));
        entries.remove(next);
        assertFalse(rows.valid(stamp));
    }
}
