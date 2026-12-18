package com.haikalat.host.minecraft.section;

import net.minecraft.core.SectionPos;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.lighting.LayerLightEventListener;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LightSnapshotsTest {
    @Test void oneAddressSuppliesBothLightChannelsIncludingInheritedSkyAndEmission() {
        var block=new DataLayer();
        var sky=new DataLayer();
        for (int i=0;i<4096;i++) {
            int x=i&15,z=i>>4&15,y=i>>8;
            block.set(x,y,z,(x+y+z)&15);
            sky.set(x,y,z,(x+3*y+5*z)&15);
        }
        for (int i=0;i<com.haikalat.host.renderer.api.input.Cell.COUNT;i++) {
            int a=CellAddress.source(i);
            int x=a&15,z=a>>4&15,y=a>>8&15;
            assertEquals(Math.max(7,(x+y+z)&15)<<4 | ((x+3*y+5*z)&15)<<20,
                    LightSnapshots.packed(block,sky,false,0,a,7));
            assertEquals(15<<4 | ((x+5*z)&15)<<20,LightSnapshots.packed(block,sky,true,15,a,15));
        }
        assertEquals(0xf00090,LightSnapshots.packed(null,null,true,15,0,9));
        assertEquals(0,LightSnapshots.packed(null,null,false,0,0,0));
    }

    @Test void unchangedPublishedLayersAreSharedButEditsDoNotReachWorkers() {
        var snapshots=new LightSnapshots();
        assertNull(snapshots.copy(null));
        var source=new DataLayer(15);
        var sky=snapshots.copy(source);
        assertNotSame(source,sky);
        assertSame(sky,snapshots.copy(new DataLayer(15)));
        assertTrue(source.isDefinitelyHomogenous());
        source.set(7,2,11,4);
        var before=snapshots.copy(source);
        assertSame(before,snapshots.copy(source));
        assertNotSame(before.getData(),source.getData());
        source.set(7,2,11,1);
        var after=snapshots.copy(source);
        assertEquals(15,sky.get(7,2,11));
        assertEquals(4,before.get(7,2,11));
        assertEquals(1,after.get(7,2,11));
        source.fill(0);
        assertEquals(0,snapshots.copy(source).get(7,2,11));
        assertEquals(1,after.get(7,2,11));
    }

    @Test void expandedLightLayersShareOnlyWhenEveryNibbleMatches() {
        var snapshots=new LightSnapshots();
        for (int value:new int[]{0,15}) {
            var dense = new DataLayer(value);
            dense.getData();
            assertFalse(dense.isDefinitelyHomogenous());
            var published = snapshots.copy(dense);
            assertSame(snapshots.copy(new DataLayer(value)),published);
            dense.set(3,11,7,9);
            var edited = snapshots.copy(dense);
            assertNotSame(published,edited);
            assertEquals(9,edited.get(3,11,7));
            assertEquals(value,published.get(3,11,7));
            dense.set(3,11,7,value);
            assertSame(published,snapshots.copy(dense));
            assertEquals(9,edited.get(3,11,7));
        }
    }

    @Test void consecutiveSkyGapsReuseThePublishedUpperLayer() {
        var snapshots=new LightSnapshots();
        var source=new DataLayer(15);
        source.set(2,0,3,7);
        var upper=snapshots.copy(source);
        var sky=LayerLightEventListener.DummyLightLayerEventListener.INSTANCE;
        for (boolean gap:new boolean[]{false,true}) {
            var above=new Region.Part(null,null,null,upper,gap,null,null);
            var layer=snapshots.inheritedSky(above,sky,SectionPos.of(0,-1,0),12);
            assertSame(upper,layer);
            assertEquals(7,layer.get(2,0,3));
        }
        assertNull(snapshots.inheritedSky(null,sky,SectionPos.of(0,-1,0),12));
    }

    @Test void evictionDoesNotRecycleAnArrayHeldByAJob() {
        var snapshots=new LightSnapshots();
        var source=new DataLayer();
        source.set(2,2,3,9);
        var worker=snapshots.copy(source);
        for (int i=0;i<4096;i++) {
            var next=new DataLayer(i&15);
            next.set(2,2,3,i&7);
            assertEquals(i&7,snapshots.copy(next).get(2,2,3));
        }
        assertEquals(9,worker.get(2,2,3));
    }
}
