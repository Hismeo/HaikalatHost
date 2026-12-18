package com.haikalat.host.renderer.entity.animation;

import com.haikalat.host.renderer.api.input.EntityBatch.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class JointPoseTest {
    final State state = new State();
    final Motion motion = new Motion();

    @Test void standPoseAndPlateUseSeparateAnglesAndStopWobbling() {
        state.rig=Rig.STAND;
        state.yaw=-90;
        state.sinceHit=1;
        state.angles.head.set(45,-15,6);
        state.angles.leftArm.set(0,0,90);
        state.angles.rightArm.set(0,0,-90);
        state.arms=true;
        state.plate=false;
        BodyPose.motion(state,motion);
        assertEquals(Math.PI/4,motion.pose.head.x,1e-6);
        assertEquals(Math.PI/2,motion.pose.leftArm.z,1e-6);
        assertEquals(-Math.PI/2,motion.pose.rightArm.z,1e-6);
        assertEquals(Math.PI/2,motion.plateYaw,1e-6);
        assertTrue(motion.arms);
        assertFalse(motion.plate);
        assertNotEquals(0f,motion.wobble);
        state.sinceHit=5;
        BodyPose.motion(state,motion);
        assertEquals(0f,motion.wobble);
    }

    @Test void twoDiagonalLegPairsStayInPhaseAndStopWhenSeated() {
        state.rig=Rig.QUADRUPED;
        state.head0=state.head=90;
        state.alive=true;
        state.stride=.8f;
        BodyPose.motion(state,motion);
        assertEquals(1.12,motion.pose.rightLeg.x,1e-6);
        assertEquals(-1.12,motion.pose.leftLeg.x,1e-6);
        assertEquals(motion.pose.rightLeg.x,motion.pose.leftArm.x);
        assertEquals(motion.pose.leftLeg.x,motion.pose.rightArm.x);
        assertEquals(Math.PI/2,motion.pose.head.y,1e-6);
        state.sitting=true;
        BodyPose.motion(state,motion);
        assertEquals(0,motion.pose.rightLeg.x,1e-6);
    }

    @Test void grazingAndFlappingAreIndependentAcrossReusedRows() {
        state.rig=Rig.SHEEP;
        state.grazing=.75f;
        state.grazingPitch=.4f;
        BodyPose.motion(state,motion);
        assertEquals(.4f,motion.pose.head.x);
        assertEquals(12.75f/16,motion.headY);
        state.rig=Rig.CHICKEN;
        state.tick=.5f;
        state.speed0=.25f;
        state.speed=.75f;
        state.flap0=0;
        state.flap=(float)Math.PI;
        BodyPose.motion(state,motion);
        assertEquals(1f,motion.bob,1e-6);
        assertEquals(motion.bob,motion.pose.rightArm.z);
        assertEquals(-motion.bob,motion.pose.leftArm.z);
        assertEquals(0f,motion.pose.head.x);
        state.rig=Rig.CUSTOM;
        state.bob=16;
        BodyPose.motion(state,motion);
        assertEquals(Rig.CUSTOM,motion.rig);
        assertEquals(16f,motion.bob);
    }
}
