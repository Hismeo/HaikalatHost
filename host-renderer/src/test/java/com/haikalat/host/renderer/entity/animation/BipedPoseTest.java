package com.haikalat.host.renderer.entity.animation;

import com.haikalat.host.renderer.api.input.Biped.Arm;
import com.haikalat.host.renderer.api.input.EntityBatch.Motion;
import com.haikalat.host.renderer.api.input.EntityBatch.Rig;
import com.haikalat.host.renderer.api.input.EntityBatch.State;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class BipedPoseTest {
    private static final float PI = (float)Math.PI;
    private final State state = new State();
    private final Motion motion = new Motion();

    BipedPoseTest() {
        state.rig = Rig.PLAYER;
        state.alive = true;
        state.biped.rightMain = state.biped.attackRight = true;
        state.biped.right = state.biped.left = Arm.EMPTY;
    }

    @Test void walkUsesOpposingArmsAndLegsAndResetsOffsetsOnReuse() {
        var b = state.biped;
        b.crouched = b.crouchView = b.chestArmor = true;
        state.stride = 1;
        state.attack = .24f;
        BodyPose.motion(state,motion);
        assertEquals(4.2f,motion.offsets.head);
        assertEquals(.8f,motion.offsets.capeY);
        assertEquals(4,motion.offsets.legZ);
        assertNotEquals(0,motion.offsets.shoulderZ);
        state.attack = 0;
        b.crouched = b.crouchView = b.chestArmor = false;
        BodyPose.motion(state,motion);
        var p = motion.pose;
        assertEquals(0,p.body.y);
        assertEquals(0,motion.offsets.shoulderZ);
        assertEquals(0,motion.offsets.head);
        assertEquals(0,motion.offsets.capeY);
        assertEquals(1.4f,p.rightLeg.x);
        assertEquals(-1.4f,p.leftLeg.x);
        assertEquals(1,p.leftArm.x);
        assertEquals(-1,p.rightArm.x);
    }

    @Test void twoHandedOffhandWinsAndUsingTheOtherHandDoesNotReuseTheBow() {
        var b = state.biped;
        b.right = Arm.ITEM;
        b.left = Arm.BOW;
        b.twoHandOff = true;
        BodyPose.motion(state,motion);
        assertEquals(-PI/2,motion.pose.rightArm.x);
        assertEquals(-.5f,motion.pose.rightArm.y);
        assertEquals(.1f,motion.pose.leftArm.y);
        b.using = b.useRight = true;
        BodyPose.motion(state,motion);
        assertEquals(-PI/10,motion.pose.rightArm.x);
        assertEquals(0,motion.pose.leftArm.y);
    }

    @Test void skeletonAndZombieMeleeRecoverInOppositeDirections() {
        state.biped.aggressive = true;
        state.attack = .5f;
        state.rig = Rig.SKELETON;
        BodyPose.motion(state,motion);
        float swing = -motion.pose.rightArm.x-PI/2;
        assertTrue(swing > 0);
        state.rig = Rig.ZOMBIE;
        BodyPose.motion(state,motion);
        assertEquals(swing,motion.pose.rightArm.x+PI/1.5f,1e-6f);
        assertEquals(-motion.pose.rightArm.y,motion.pose.leftArm.y);
    }

    @Test void strokeBlendsTheShortestArcAndLeavesAnAttackingArmAlone() {
        var b = state.biped;
        state.attack = .4f;
        state.walk = 15;
        BodyPose.motion(state,motion);
        var copy = new org.joml.Vector3f(motion.pose.rightArm);
        b.previousPitch = .98f*PI;
        state.pitch = -170;
        b.swimAmount = .5f;
        BodyPose.motion(state,motion);
        assertTrue(motion.pose.head.x > PI);
        assertEquals(copy.y,motion.pose.rightArm.y);
        assertEquals(copy.z,motion.pose.rightArm.z);
        for (var action : Arm.values()) for (float t : new float[]{0,7,14,21,22,25.75f,26}) {
            b.left = b.right = action;
            b.charge = t / 26;
            state.walk = t;
            BodyPose.motion(state,motion);
            assertTrue(motion.pose.leftArm.isFinite());
            assertTrue(motion.pose.rightLeg.isFinite());
        }
    }
}
