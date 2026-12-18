package com.haikalat.host.renderer.entity.animation;

import com.haikalat.host.renderer.api.input.EntityBatch.Motion;
import com.haikalat.host.renderer.api.input.EntityBatch.Rig;
import com.haikalat.host.renderer.api.input.EntityBatch.State;
import com.haikalat.host.renderer.scene.GameAngles;

/** Evaluates only the joints owned by the selected rig. Other model parts retain their bind pose. */
final class JointPose {
    private static final float RAD = (float)(Math.PI / 180);

    static void apply(State s, Motion m) {
        m.rig = s.rig;
        switch (s.rig) {
            case STAND -> stand(s,m);
            case QUADRUPED, SHEEP, CHICKEN, CREEPER -> walk(s,m);
            case SPIDER -> spider(m);
            case MAGMA, SLIME -> {
                m.squish=s.squish0+m.tick*(s.squish-s.squish0);
                if (s.rig==Rig.MAGMA) {
                    float stretch=Math.max(0,m.squish);
                    for (int i=0;i<8;i++) m.segments[i]=(i-4)*stretch*1.7f;
                }
            }
            case SQUID -> {
                m.bob=s.tentacle0+m.tick*(s.tentacle-s.tentacle0);
                m.tilt=(s.tilt0+m.tick*(s.tilt-s.tilt0))*RAD;
                m.roll=(s.roll0+m.tick*(s.roll-s.roll0))*RAD;
            }
            case GHAST -> {
                for (int i=0;i<9;i++) m.segments[i]=.2f*GameAngles.sin(m.bob*.3f+i)+.4f;
            }
            case BLAZE -> blaze(m,s.rodStep);
            case GOLEM -> golem(s,m);
            case COD, SALMON -> fish(s,m);
            case ENDERMAN -> enderman(s,m);
            case VILLAGER -> villager(s,m);
            case PLAYER, ZOMBIE, SKELETON -> BipedPose.apply(s,m);
            case CUSTOM -> { }
        }
    }

    private static final float QUARTER=(float)Math.PI/4;
    private static final float[] PAIR_ANGLE={QUARTER,QUARTER/2,-QUARTER/2,-QUARTER};
    private static final float[] PHASE={0,(float)Math.PI,(float)Math.PI/2,(float)(Math.PI*1.5)};

    private static void fish(State s,Motion m) {
        boolean salmon=s.rig==Rig.SALMON;
        float speed=salmon && s.beached ? 1.7f : 1;
        float wave=GameAngles.sin(speed*.6f*m.bob);
        float amplitude=salmon && s.beached ? 1.3f : 1;
        m.wobble=amplitude*4.3f*wave*RAD;
        m.segments[0]=(salmon ? -amplitude*.25f : -(s.beached?1.5f:1)*.45f)*wave;
    }

    private static float triangle(float time,float period) {
        float quarter=period*.25f;
        return (Math.abs(time%period-period*.5f)-quarter)/quarter;
    }

    private static void golem(State s,Motion m) {
        var p=m.pose;
        m.wobble=s.rocking ? 6.5f*triangle(s.walk+6,13)*RAD : 0;
        p.head.set(m.pitch*RAD,m.head*RAD,0);
        float gait=1.5f*triangle(m.walk,13);
        p.leftLeg.x=gait*m.stride;
        p.rightLeg.x=-p.leftLeg.x;
        if (s.strikeTicks>0) {
            p.rightArm.x=p.leftArm.x=-2+1.5f*triangle(s.strikeTicks-s.tick,10);
        } else if (s.flowerTicks>0) {
            p.rightArm.x=-.8f+.025f*triangle(s.flowerTicks,70);
            p.leftArm.x=0;
        } else {
            p.rightArm.x=(-.2f+gait)*m.stride;
            p.leftArm.x=(-.2f-gait)*m.stride;
        }
    }

    private static void enderman(State s,Motion m) {
        BipedPose.apply(s,m);
        var p=m.pose;
        var o=m.offsets;
        o.head=-13;
        m.headY=s.creepy ? -18 : -13;
        o.body=-14;
        o.hip=-5;
        o.shoulder=-12;
        o.shoulderX=5;
        o.legZ=o.shoulderZ=0;
        p.body.x=0;
        p.rightLeg.x=Math.clamp(p.rightLeg.x*.5f,-.4f,.4f);
        p.leftLeg.x=Math.clamp(p.leftLeg.x*.5f,-.4f,.4f);
        if (s.carrying) {
            p.rightArm.x=p.leftArm.x=-.5f;
            p.rightArm.z=.05f;
            p.leftArm.z=-.05f;
        } else {
            p.rightArm.x=Math.clamp(p.rightArm.x*.5f,-.4f,.4f);
            p.leftArm.x=Math.clamp(p.leftArm.x*.5f,-.4f,.4f);
        }
    }

    private static void blaze(Motion m,float step) {
        m.pose.head.set(m.pitch*RAD,m.head*RAD,0);
        float time=m.bob*(float)Math.PI;
        ring(m,0,-.1f*time,9,-2,step);
        ring(m,4,QUARTER+.03f*time,7,2,step);
        ring(m,8,.47123894f-.05f*time,5,11,step);
    }

    private static void ring(Motion m,int start,float angle,int radius,int height,float step) {
        for (int rod=start;rod<start+4;rod++,angle+=step) {
            float wave=start==8 ? (1.5f*rod+m.bob)*.5f : (2*rod+m.bob)*.25f;
            int at=rod*3;
            m.segments[at]=radius*GameAngles.cos(angle);
            m.segments[at+1]=height+GameAngles.cos(wave);
            m.segments[at+2]=radius*GameAngles.sin(angle);
        }
    }

    private static void spider(Motion m) {
        m.pose.head.set(m.pitch*RAD,m.head*RAD,0);
        float phase=m.walk*.6662f;
        for (int i=0;i<4;i++) {
            float rest=i==0 || i==3 ? QUARTER : .58119464f;
            m.legYaw[i]=PAIR_ANGLE[i]-GameAngles.cos(2*phase+PHASE[i])*.4f*m.stride;
            m.legRoll[i]=Math.abs(GameAngles.sin(phase+PHASE[i])*.4f)*m.stride-rest;
        }
    }

    private static void villager(State s,Motion m) {
        walk(s,m);
        if (s.unhappy) {
            m.pose.head.x=.4f;
            m.pose.head.z=.3f*GameAngles.sin(.45f*m.bob);
        }
        m.pose.rightLeg.x*=.5f;
        m.pose.leftLeg.x*=.5f;
    }

    private static void stand(State s, Motion m) {
        var source = s.angles;
        var pose = m.pose;
        pose.head.set(source.head).mul(RAD);
        pose.body.set(source.body).mul(RAD);
        pose.rightArm.set(source.rightArm).mul(RAD);
        pose.leftArm.set(source.leftArm).mul(RAD);
        pose.rightLeg.set(source.rightLeg).mul(RAD);
        pose.leftLeg.set(source.leftLeg).mul(RAD);
        m.arms = s.arms;
        m.plate = s.plate;
        m.plateYaw = -s.yaw * RAD;
        float elapsed = s.sinceHit + s.tick;
        m.wobble = elapsed < 5 ? GameAngles.sin(elapsed / 1.5f * (float)Math.PI) * 3 * RAD : 0;
    }

    private static void walk(State s, Motion m) {
        var p = m.pose;
        p.head.set(m.pitch * RAD,m.head * RAD,0);
        if (s.rig == Rig.SHEEP) {
            m.headY = (6 + 9 * s.grazing) / 16;
            p.head.x = s.grazingPitch;
        }
        float phase = m.walk * .6662f;
        float a = GameAngles.cos(phase) * 1.4f * m.stride;
        float b = GameAngles.cos(phase + (float)Math.PI) * 1.4f * m.stride;
        p.rightLeg.set(a,0,0);
        p.leftLeg.set(b,0,0);
        if (s.rig == Rig.CHICKEN) {
            float flap = s.flap0 + s.tick * (s.flap - s.flap0);
            float speed = s.speed0 + s.tick * (s.speed - s.speed0);
            m.bob = (GameAngles.sin(flap) + 1) * speed;
            p.rightArm.set(0,0,m.bob);
            p.leftArm.set(0,0,-m.bob);
        } else {
            p.rightArm.set(b,0,0);
            p.leftArm.set(a,0,0);
        }
    }

    private JointPose() {}
}
