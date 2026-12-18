package com.haikalat.host.renderer.entity.animation;

import com.haikalat.host.renderer.api.input.EntityBatch.Motion;
import com.haikalat.host.renderer.api.input.EntityBatch.Rig;
import com.haikalat.host.renderer.api.input.EntityBatch.State;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CreaturePoseTest {
    private final State state=new State();
    private final Motion motion=new Motion();

    private Matrix4f body(Rig rig) {
        state.rig=rig;
        state.textureScale=state.scale=1;
        state.alive=true;
        BodyPose.motion(state,motion);
        var pose=new Matrix4f();
        BodyPose.apply(state,motion,new Matrix4f(),pose,new Quaternionf());
        return pose;
    }

    @Test void chargingChangesTheBodyAndTheOverlayOnDifferentSchedules() {
        state.swelling=.35f;
        var pulse=body(Rig.CREEPER);
        assertEquals(.5f,state.whiten);
        assertNotEquals(Math.abs(pulse.m00()),Math.abs(pulse.m11()));
        state.swelling=.65f;
        body(Rig.CREEPER);
        assertEquals(0,state.whiten);
        state.swelling=.95f;
        assertTrue(Math.abs(body(Rig.CREEPER).m00())>1.25f);
        assertEquals(.95f,state.whiten);
    }

    @Test void spiderTiltAndChildScaleDoNotLeakToTheNextModel() {
        state.caveSpider=true;
        state.stride=1;
        assertEquals(.7f,Math.abs(body(Rig.SPIDER).m00()),1e-6);
        assertEquals((float)Math.PI/4-.4f,motion.legYaw[0],1e-6);
        assertEquals(-(float)Math.PI/4,motion.legRoll[0],1e-6);
        assertNotEquals(motion.legRoll[1],motion.legRoll[2]);
        state.caveSpider=false;
        assertEquals(1f,Math.abs(body(Rig.SPIDER).m00()),1e-6);
        state.ageScale=.5f;
        state.unhappy=true;
        state.bob=4;
        assertEquals(.46875f,Math.abs(body(Rig.VILLAGER).m00()),1e-6);
        assertEquals(.4f,motion.pose.head.x);
        assertNotEquals(0,motion.pose.head.z);
        state.unhappy=false;
        state.ageScale=1;
        body(Rig.VILLAGER);
        assertEquals(0,motion.pose.head.z);
        assertEquals(.7f,motion.pose.rightLeg.x,1e-6);
    }
}
