package com.haikalat.host.renderer.entity.layer;

import com.haikalat.host.renderer.api.input.EntityBatch.Tether;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LeashTest {
    @Test void verticalRopeHasWidthAndEachStripSegmentBorrowsTheNewPairsLight() {
        Tether rope=new Tether();
        rope.offsetY=1;
        rope.holderY=3;
        rope.holderLight=0xf000f0;
        int[] count=new int[1];
        var mesh=new Leash((x,y,z,color,u,v,light) -> {
            assertTrue(Float.isFinite(y) && y>=1 && y<3.026f);
            assertEquals(.0125f,Math.abs(x-4),.000001f);
            assertEquals(0,z);
            int pair=count[0]/4;
            int step=pair<24 ? pair+1 : 47-pair;
            assertEquals((int)((step/24f)*15)*0x100010, light);
            count[0]++;
        });
        mesh.emit(rope,0,new Matrix4f().translate(4,0,0));
        assertEquals(2*24*4,count[0]);
    }

    @Test void eachSegmentIsFlatAndAlternatesAtTheJoin() {
        Tether rope = new Tether();
        rope.holderX = 2;
        int[] values = new int[192], index = {0};
        new Leash((x,y,z,color,u,v,light) -> values[index[0]++]=color).emit(rope,0,new Matrix4f());
        for (int i=0; i<192; i+=4) {
            for (int j=1; j<4; j++) assertEquals(values[i],values[i+j]);
            if (i>0 && i!=96) assertNotEquals(values[i-4],values[i]);
        }
    }

    @Test void animalRotationMovesOnlyTheAttachmentAndTheLowerEndSags() {
        Tether rope=new Tether();
        rope.offsetX=1;
        rope.bodyYaw=90;
        rope.holderY=-2;
        rope.holderZ=5;
        int[] count=new int[1];
        var mesh=new Leash((x,y,z,color,u,v,light) -> {
            if (count[0]==0) assertEquals(1,z,.0001f);
            if (count[0]==12*4) assertEquals(-1.5f,y,.0001f);
            if (count[0]==24*4) assertEquals(5,z,.0001f);
            count[0]++;
        });
        mesh.emit(rope,0,new Matrix4f());
        assertEquals(192,count[0]);
    }
}
