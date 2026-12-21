package com.haikalat.host.minecraft.neoforge.model;

import io.netty.buffer.Unpooled;
import net.minecraft.core.IdMapper;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.level.chunk.PalettedContainer;
import org.junit.jupiter.api.Test;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

class ExtraGeometryTest {
    private static PalettedContainer<Object> blocks(Object initial) {
        return new PalettedContainer<>(new IdMapper<>(),initial,PalettedContainer.Strategy.SECTION_STATES);
    }

    @Test void fullPacketReadCannotRewriteSingleValueAlreadyPublishedToWorkers() {
        var stone=new Object();
        var sand=new Object();
        var ids=new IdMapper<>();
        ids.add(stone);
        ids.add(sand);
        var live=new PalettedContainer<>(ids,stone,PalettedContainer.Strategy.SECTION_STATES);
        var replacement=new PalettedContainer<>(ids,sand,PalettedContainer.Strategy.SECTION_STATES);
        var mixed=blocks(stone);
        mixed.set(7,5,3,sand);
        var independent=mixed.copy();
        var parts=Arrays.asList(live.copy(),null,independent);
        ExtraGeometry.isolateSingles(parts);
        var packet=new FriendlyByteBuf(Unpooled.buffer());
        try {
            replacement.write(packet);
            live.read(packet);
        } finally {
            packet.release();
        }
        assertSame(sand,live.get(7,5,3));
        assertSame(stone,parts.getFirst().get(7,5,3));
        assertFalse(ExtraGeometry.sameBlocks(live,parts.getFirst()));
        assertNull(parts.get(1));
        assertSame(independent,parts.get(2));
    }

    @Test void compareAllStorageWordsEvenWhenPaletteAndContainerStayTheSame() {
        var empty=new Object();
        var stone=new Object();
        var live=blocks(empty);
        var air=live.copy();
        assertTrue(ExtraGeometry.sameBlocks(live,air));
        live.set(0,0,0,stone);
        assertFalse(ExtraGeometry.sameBlocks(live,air));
        var before=live.copy();
        assertTrue(ExtraGeometry.sameBlocks(live,before));
        live.set(15,15,15,stone);
        assertFalse(ExtraGeometry.sameBlocks(live,before));
        assertSame(empty,before.get(15,15,15));
        live.set(15,15,15,empty);
        assertTrue(ExtraGeometry.sameBlocks(live,before));
    }

    @Test void sameIndicesNeedTheSamePaletteEntriesForSmallAndLargePalettes() {
        var empty=new Object();
        for (int choices:new int[]{1,32}) {
            var live=blocks(empty);
            var other=blocks(empty);
            for (int i=0;i<choices;i++) {
                var state=new Object();
                live.set(i&15,i>>4,0,state);
                other.set(i&15,i>>4,0,i==choices-1 ? new Object() : state);
            }
            assertArrayEquals(live.data.storage().getRaw(),other.data.storage().getRaw());
            assertTrue(ExtraGeometry.sameBlocks(live,live.copy()));
            assertFalse(ExtraGeometry.sameBlocks(live,other.copy()));
        }
    }
}
