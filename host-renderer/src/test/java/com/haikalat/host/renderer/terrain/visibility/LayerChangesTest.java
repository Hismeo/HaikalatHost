package com.haikalat.host.renderer.terrain.visibility;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LayerChangesTest {
    private final LayerChanges delta=new LayerChanges();

    @Test void updatesAreRelativeToTheLastSuccessfulUpload() {
        long version=delta.applied();
        delta.replace(12,true,true);
        delta.replace(13,true,true);
        delta.replace(12,true,true);
        assertEquals(2,delta.editsSince(version));
        assertEquals(12,delta.row(0));
        assertEquals(13,delta.row(1));
        assertEquals(0,delta.editsSince(-1));
        long next=delta.applied();
        assertNotEquals(version,next);
        delta.replace(14,true,true);
        assertEquals(0,delta.editsSince(version));
        assertEquals(1,delta.editsSince(next));
    }

    @Test void anOrderChangeOutsideThisLayerRequiresANewMapAtItsNextEdit() {
        long version=delta.applied();
        delta.reordered(false);
        assertEquals(version,delta.revision());
        delta.replace(7,true,true);
        assertNotEquals(version,delta.revision());
        assertEquals(0,delta.editsSince(version));
    }

    @Test void membershipChangesAndOverflowForceAFullUpload() {
        long version=delta.applied();
        delta.replace(5,false,false);
        assertEquals(version,delta.revision());
        delta.replace(5,true,true);
        delta.replace(7,false,true);
        assertEquals(0,delta.editsSince(version));
        version=delta.applied();
        delta.replace(7,true,false);
        assertEquals(0,delta.editsSince(version));
        version=delta.applied();
        for (int i=0;i<LayerChanges.MAX_PATCHES;i++) delta.replace(i,true,true);
        assertEquals(LayerChanges.MAX_PATCHES,delta.editsSince(version));
        delta.replace(20,true,true);
        assertEquals(0,delta.editsSince(version));
    }
}
