package com.haikalat.host.renderer.particle.batch;

import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class BillboardCornersTest {
    @Test void mutableOrientationAndIndependentPositionsAreResampled() {
        var corners=new BillboardCorners();
        var q=new Quaternionf();
        corners.rotate(q);
        assertEquals(new Vector3f(6,3,6),corners.vertex(0,2,4,5,6));
        q.rotateY(.7f);
        corners.rotate(q);
        assertEquals(new Vector3f(1,-1,0).rotate(q).mul(3).add(0,1,2),corners.vertex(0,3,0,1,2));
        assertEquals(0xff007fff,BillboardCorners.rgba(1,.5f,0,1));
    }
}
