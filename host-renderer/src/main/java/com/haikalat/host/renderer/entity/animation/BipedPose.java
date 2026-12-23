package com.haikalat.host.renderer.entity.animation;

import com.haikalat.host.renderer.api.input.Biped;
import com.haikalat.host.renderer.api.input.Biped.Arm;
import com.haikalat.host.renderer.api.input.EntityBatch.Joints;
import com.haikalat.host.renderer.api.input.EntityBatch.Motion;
import com.haikalat.host.renderer.api.input.EntityBatch.Rig;
import com.haikalat.host.renderer.api.input.EntityBatch.State;
import org.joml.Vector3f;
import static com.haikalat.host.renderer.scene.GameAngles.cos;
import static com.haikalat.host.renderer.scene.GameAngles.sin;

/** Resolve named joints in model space before armor, item and clothing layers read them. */
//TODO  你的兼容性脑子是被吃了吗 asm doit 这才是asm该用的地方而且 给他框起来而不是用asm写什么狗屎守卫
final class BipedPose {
    private static final float PI = (float)Math.PI, RAD = (float)(Math.PI/180);
    private static final float HALF_PI = PI / 2;

    static void apply(State state, Motion motion) {
        Biped b = state.biped;
        Joints p = motion.pose;
        Biped.Offsets roots = motion.offsets;
        float pitch = motion.pitch * RAD;
        if (b.gliding) pitch = -PI/4;
        else if (b.swimAmount > 0) pitch = turn(b.swimAmount,b.previousPitch,b.swimming ? -PI/4 : pitch);
        p.head.set(pitch,motion.head * RAD,0);
        p.body.zero();
        roots.shoulderX = 5;
        roots.shoulderZ = 0;
        stride(b,p,motion,state.sitting);
        if (b.using) {
            arm(p,b,b.useRight);
        } else {
            boolean first = b.rightMain == b.twoHandOff;
            arm(p,b,first);
            arm(p,b,!first);
        }
        if (state.attack > 0) strike(p,roots,state.attack,b.attackRight);
        stance(b,p,roots);
        boolean melee = state.rig == Rig.ZOMBIE || state.rig == Rig.SKELETON && b.aggressive && !b.hasBow;
        if (melee) {
            reach(p,state.attack,state.rig == Rig.ZOMBIE,b.aggressive);
            sway(p.rightArm,motion.bob,1);
            sway(p.leftArm,motion.bob,-1);
        } else {
            if (b.right != Arm.SPYGLASS) sway(p.rightArm,motion.bob,1);
            if (b.left != Arm.SPYGLASS) sway(p.leftArm,motion.bob,-1);
            if (b.swimAmount > 0) stroke(p,b,motion.walk,state.attack);
        }
        if (b.swimAmount > 0) {
            float kick = motion.walk * .33333334f;
            p.leftLeg.x = mix(b.swimAmount,p.leftLeg.x,.3f*cos(kick+PI));
            p.rightLeg.x = mix(b.swimAmount,p.rightLeg.x,.3f*cos(kick));
        }
    }

    private static void stride(Biped b, Joints p, Motion motion, boolean sitting) {
        float drag = 1;
        if (b.gliding) {
            float v = b.speedSquared / .2f;
            drag = Math.max(1,v*(v*v));
        }
        float phase = motion.walk * .6662f;
        float a = cos(phase), c = cos(phase+PI);
        float amount = motion.stride;
        p.rightArm.set(c * amount / drag,0,0);
        p.leftArm.set(a * amount / drag,0,0);
        if (sitting) {
            p.leftArm.x -= PI/5;
            p.rightArm.x -= PI/5;
            p.leftLeg.set(-1.4137167f,-PI/10,-.07853982f);
            p.rightLeg.set(-1.4137167f,PI/10,.07853982f);
        } else {
            p.rightLeg.set(a * 1.4f * amount / drag,.005f,.005f);
            p.leftLeg.set(c * 1.4f * amount / drag,-.005f,-.005f);
        }
    }

    private static void arm(Joints p, Biped b, boolean right) {
        Vector3f hand = right ? p.rightArm : p.leftArm;
        Vector3f other = right ? p.leftArm : p.rightArm;
        float side = right ? 1 : -1;
        float yaw = p.head.y, pitch = p.head.x;
        switch (right ? b.right : b.left) {
            case EMPTY -> hand.y = 0;
            case ITEM -> hand.set(hand.x*.5f - PI/10,0,0);
            case BRUSH -> hand.set(hand.x*.5f - PI/5,0,0);
            case SPEAR -> hand.set(hand.x*.5f - PI,0,0);
            case BLOCK -> {
                hand.x = hand.x*.5f - .9424779f + Math.clamp(pitch,(float)(-Math.PI*4/9),.43633232f);
                hand.y = -side * 30 * RAD + Math.clamp(yaw,-PI/6,PI/6);
            }
            case SPYGLASS -> {
                hand.x = Math.clamp(pitch - 1.9198622f - (b.crouchView ? PI/12 : 0),-2.4f,3.3f);
                hand.y = yaw - side*PI/12;
            }
            case HORN -> {
                hand.x = Math.clamp(pitch,-1.2f,1.2f) - 1.4835298f;
                hand.y = yaw - side*PI/6;
            }
            case BOW -> {
                hand.x = other.x = pitch - HALF_PI;
                hand.y = yaw - side*.1f;
                other.y = yaw + side*.1f + side*.4f;
            }
            case CHARGE -> {
                hand.set(-.97079635f,-.8f*side,0);
                other.set(mix(b.charge,hand.x,-HALF_PI),side*mix(b.charge,.4f,.85f),0);
            }
            case AIM -> {
                hand.set(pitch-HALF_PI+.1f,yaw-.3f*side,0);
                other.set(pitch-1.5f,yaw+.6f*side,0);
            }
        }
    }

    private static void strike(Joints p, Biped.Offsets roots, float attack, boolean right) {
        float twist = sin((float)Math.sqrt(attack) * (2*PI)) * (right ? .2f : -.2f);
        p.body.y = twist;
        roots.shoulderX = cos(twist)*5;
        roots.shoulderZ = sin(twist)*5;
        p.rightArm.y += twist;
        p.leftArm.y += twist;
        p.leftArm.x += twist;
        Vector3f hand = right ? p.rightArm : p.leftArm;
        float t = 1-attack;
        t *= t;
        float arc = sin(attack*PI);
        hand.x -= sin((1-t*t)*PI)*1.2f + arc*(.7f-p.head.x)*.75f;
        hand.y += twist*2;
        hand.z -= arc*.4f;
    }

    private static void stance(Biped b, Joints p, Biped.Offsets roots) {
        boolean low = b.crouched;
        roots.head = low ? 4.2f : 0;
        roots.body = low ? 3.2f : 0;
        roots.shoulder = low ? 5.2f : 2;
        roots.hip = low ? 12.2f : 12;
        roots.legZ = low ? 4 : 0;
        if (low) {
            p.body.x = .5f;
            p.rightArm.x += .4f;
            p.leftArm.x += .4f;
        }
        roots.capeY = b.chestArmor ? (b.crouchView ? .8f : -.85f) : (b.crouchView ? 1.85f : 0);
        roots.capeZ = b.chestArmor ? (b.crouchView ? .3f : -1.1f) : (b.crouchView ? 1.4f : 0);
    }

    private static void reach(Joints p, float attack, boolean zombie, boolean aggressive) {
        float hit = sin(attack*PI), recovery = 1-attack;
        float lift = hit*1.2f - sin((1-recovery*recovery)*PI)*.4f;
        float pitch = zombie ? -PI/(aggressive ? 1.5f : 2.25f) + lift : -HALF_PI - lift;
        float yaw = .1f - hit*.6f;
        p.rightArm.set(pitch,-yaw,0);
        p.leftArm.set(pitch,yaw,0);
    }

    private static void sway(Vector3f arm, float age, int side) {
        arm.z += side * (cos(age*.09f)*.05f + .05f);
        arm.x += side * sin(age*.067f)*.05f;
    }

    private static void stroke(Joints p, Biped b, float walk, float attack) {
        if (b.using) return;
        float l = !b.attackRight && attack > 0 ? 0 : b.swimAmount;
        float r = b.attackRight && attack > 0 ? 0 : b.swimAmount;
        float phase = walk % 26;
        float lift, left, right;
        if (phase < 14) {
            lift = 0;
            float spread = 1.8707964f * (phase*phase - 65*phase) / -714;
            left = PI + spread;
            right = PI - spread;
        } else if (phase < 22) {
            float t = (phase-14) / 8;
            lift = HALF_PI*t;
            left = 5.012389f - 1.8707964f*t;
            right = 1.2707963f + 1.8707964f*t;
        } else {
            lift = HALF_PI - HALF_PI*((phase-22)/4);
            left = right = PI;
        }
        var a = p.leftArm;
        var c = p.rightArm;
        a.set(turn(l,a.x,lift),turn(l,a.y,PI),turn(l,a.z,left));
        c.set(mix(r,c.x,lift),mix(r,c.y,PI),mix(r,c.z,right));
    }

    private static float mix(float t, float a, float b) { return a + t*(b-a); }
    private static float turn(float t, float a, float b) {
        float arc = (b-a) % (2*PI);
        if (arc < -PI) arc += 2*PI;
        if (arc >= PI) arc -= 2*PI;
        return a + t*arc;
    }

    private BipedPose() {}
}
