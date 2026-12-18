package com.haikalat.host.renderer.blockentity.render;

import com.haikalat.host.renderer.api.input.Cell.Face;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

class BlockModelsTest {
    @Test void lidOpensAlongAllSixBlockFacings() {
        for (Face face : Face.values()) {
            var pose=new Matrix4f().translation(.5f,.5f,.5f);
            BlockModels.orient(pose,face);
            var v=pose.transformDirection(new Vector3f(0,1,0));
            assertEquals(face.x,v.x,1e-6);
            assertEquals(face.y,v.y,1e-6);
            assertEquals(face.z,v.z,1e-6);
            assertEquals(1,pose.determinant(),1e-5);
        }
    }
}
