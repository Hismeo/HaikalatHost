package com.haikalat.host.renderer.entity.animation;

import com.haikalat.host.renderer.api.asset.Geometry;
import com.haikalat.host.renderer.api.asset.Part;
import com.haikalat.host.renderer.api.input.EntityBatch.Wings;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ElytraPoseTest {
    private final Part left=new Part(Geometry.EMPTY,new Part[0]);
    private final Part right=new Part(Geometry.EMPTY,new Part[0]);
    private final Wings wing=new Wings();

    @Test void divingFoldsTheWingsAndGlidingWinsOverCrouching() {
        wing.flying=wing.crouching=true;
        wing.vertical=-4;
        wing.speedSquared=16;
        ElytraPose.apply(left,right,wing);
        assertEquals((float)(Math.PI/12),left.rx);
        assertEquals(-left.rx,left.rz);
        assertEquals(0,left.y);
        wing.vertical=-1e-8;
        wing.speedSquared=1e-16;
        ElytraPose.apply(left,right,wing);
        assertEquals((float)(-Math.PI/2),left.rz);
        assertEquals(-left.rz,right.rz);
    }

    @Test void playerSmoothingIsAppliedOnceAndTheNextMobIgnoresIt() {
        wing.player=true;
        wing.crouching=true;
        wing.roll=-.4f;
        ElytraPose.apply(left,right,wing);
        assertEquals(.1f*.08726646f,left.ry);
        assertEquals(3f/16,right.y);
        assertEquals(-.4f+((float)(-Math.PI/4)+.4f)*.1f,left.rz);
        assertEquals(-left.ry,right.ry);
        wing.player=wing.crouching=false;
        ElytraPose.apply(left,right,wing);
        assertEquals((float)(-Math.PI/12),left.rz);
        assertEquals(0,right.y);
    }
}
